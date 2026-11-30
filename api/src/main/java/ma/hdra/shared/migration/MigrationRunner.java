package ma.hdra.shared.migration;

import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import org.bson.Document;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

/**
 * Applies pending {@link Migration}s at startup (ADR-7). Several replicas may start at once, so a lock document in
 * {@value #LOCK_COLLECTION} lets one of them migrate while the others wait; a lock left by a crashed replica is taken
 * over once it expires. Applied ids are kept in {@value #APPLIED_COLLECTION}. Any failure stops startup: the failed
 * migration is not recorded, so the next start retries it.
 *
 * <p>Runs before the readiness probe turns UP (ApplicationRunner), so no traffic reaches a replica on an old schema.
 */
@Component
public class MigrationRunner implements ApplicationRunner {

    static final String APPLIED_COLLECTION = "migrations";
    static final String LOCK_COLLECTION = "migrationLock";
    static final String LOCK_ID = "migrations";

    private static final Logger log = LoggerFactory.getLogger(MigrationRunner.class);

    private final MongoTemplate mongo;
    private final List<Migration> migrations;
    private final String owner;
    private final Duration lockTtl;
    private final Duration pollInterval;
    private final Duration waitTimeout;

    @Autowired
    MigrationRunner(MongoTemplate mongo, List<Migration> migrations, @Value("${hdra.node-id}") String nodeId) {
        this(mongo, migrations, nodeId, Duration.ofMinutes(5), Duration.ofMillis(500), Duration.ofMinutes(2));
    }

    MigrationRunner(
            MongoTemplate mongo,
            List<Migration> migrations,
            String owner,
            Duration lockTtl,
            Duration pollInterval,
            Duration waitTimeout) {
        var ids = new HashSet<String>();
        for (var m : migrations) {
            if (!ids.add(m.id())) {
                throw new IllegalArgumentException("Duplicate migration id: " + m.id());
            }
        }
        this.mongo = mongo;
        this.migrations =
                migrations.stream().sorted(Comparator.comparing(Migration::id)).toList();
        this.owner = owner;
        this.lockTtl = lockTtl;
        this.pollInterval = pollInterval;
        this.waitTimeout = waitTimeout;
    }

    @Override
    public void run(ApplicationArguments args) {
        migrate();
    }

    /** Applies every pending migration in id order, holding the lock for the whole run. */
    public void migrate() {
        acquireLock();
        try {
            for (var migration : migrations) {
                if (!isApplied(migration.id())) {
                    apply(migration);
                }
            }
        } finally {
            releaseLock();
        }
    }

    private void apply(Migration migration) {
        var started = Instant.now();
        try {
            migration.apply(mongo);
        } catch (RuntimeException e) {
            throw new MigrationException("Migration " + migration.id() + " failed", e);
        }
        var tookMs = Duration.between(started, Instant.now()).toMillis();
        mongo.insert(
                new Document("_id", migration.id())
                        .append("appliedAt", Date.from(started))
                        .append("appliedBy", owner)
                        .append("durationMs", tookMs),
                APPLIED_COLLECTION);
        log.info("Applied migration {} in {} ms", migration.id(), tookMs);
    }

    private boolean isApplied(String id) {
        return mongo.exists(Query.query(Criteria.where("_id").is(id)), APPLIED_COLLECTION);
    }

    private void acquireLock() {
        var deadline = Instant.now().plus(waitTimeout);
        while (!tryLock()) {
            if (Instant.now().isAfter(deadline)) {
                var holder = mongo.findById(LOCK_ID, Document.class, LOCK_COLLECTION);
                throw new MigrationException(
                        "Timed out after " + waitTimeout + " waiting for the migration lock held by "
                                + (holder == null ? "nobody (released meanwhile)" : holder.getString("owner")));
            }
            sleep(pollInterval);
        }
    }

    /** Insert wins when there is no lock; otherwise take over only a lock whose holder let it expire. */
    private boolean tryLock() {
        var now = new Date();
        var expiresAt = Date.from(now.toInstant().plus(lockTtl));
        try {
            mongo.insert(
                    new Document("_id", LOCK_ID).append("owner", owner).append("expiresAt", expiresAt),
                    LOCK_COLLECTION);
            return true;
        } catch (DuplicateKeyException held) {
            var takenOver = mongo.findAndModify(
                    Query.query(
                            Criteria.where("_id").is(LOCK_ID).and("expiresAt").lt(now)),
                    Update.update("owner", owner).set("expiresAt", expiresAt),
                    FindAndModifyOptions.options().returnNew(true),
                    Document.class,
                    LOCK_COLLECTION);
            return takenOver != null;
        }
    }

    private void releaseLock() {
        mongo.remove(Query.query(Criteria.where("_id").is(LOCK_ID).and("owner").is(owner)), LOCK_COLLECTION);
    }

    private static void sleep(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new MigrationException("Interrupted while waiting for the migration lock", e);
        }
    }
}
