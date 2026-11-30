package ma.hdra.shared.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

/** Story 1.1 (ADR-7): migrations run once each, in id order, one replica at a time, and fail fast. */
@Testcontainers
class MigrationRunnerIT {

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));

    static MongoClient client;
    MongoTemplate mongo;
    final List<String> applied = Collections.synchronizedList(new ArrayList<>());

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MONGO.getReplicaSetUrl());
    }

    @AfterAll
    static void disconnect() {
        client.close();
    }

    @BeforeEach
    void freshDatabase() {
        mongo = new MongoTemplate(client, "migration-it");
        mongo.getDb().drop();
        applied.clear();
    }

    @Test
    void appliesMigrationsInIdOrderAndRecordsThem() {
        runner("node-a", recording("002-b"), recording("001-a"), recording("010-c"))
                .migrate();

        assertThat(applied).containsExactly("001-a", "002-b", "010-c");
        assertThat(recordedIds()).containsExactlyInAnyOrder("001-a", "002-b", "010-c");
        assertThat(mongo.getCollection(MigrationRunner.LOCK_COLLECTION).countDocuments())
                .as("lock released")
                .isZero();
    }

    @Test
    void skipsMigrationsAlreadyApplied() {
        runner("node-a", recording("001-a")).migrate();
        applied.clear();

        runner("node-a", recording("001-a"), recording("002-b")).migrate();

        assertThat(applied).containsExactly("002-b");
    }

    @Test
    void concurrentReplicasApplyEachMigrationExactlyOnce() throws Exception {
        Map<String, AtomicInteger> counts = new ConcurrentHashMap<>();
        Migration slow = counting("001-slow", counts, Duration.ofMillis(300));
        Migration quick = counting("002-quick", counts, Duration.ZERO);
        int replicas = 4;
        var start = new CountDownLatch(1);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < replicas; i++) {
                var runner = runner("node-" + i, slow, quick);
                runs.add(pool.submit(() -> {
                    start.await();
                    runner.migrate();
                    return null;
                }));
            }
            start.countDown();
            for (var run : runs) {
                run.get();
            }
        }

        assertThat(counts).containsOnlyKeys("001-slow", "002-quick");
        assertThat(counts.values()).allSatisfy(c -> assertThat(c).hasValue(1));
    }

    @Test
    void failingMigrationStopsTheRunIsNotRecordedAndReleasesTheLock() {
        Migration broken = migration("002-broken", m -> {
            throw new IllegalStateException("boom");
        });

        assertThatThrownBy(() -> runner("node-a", recording("001-a"), broken, recording("003-c"))
                        .migrate())
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("002-broken")
                .hasRootCauseMessage("boom");

        assertThat(applied).containsExactly("001-a");
        assertThat(recordedIds()).containsExactly("001-a");
        assertThat(mongo.getCollection(MigrationRunner.LOCK_COLLECTION).countDocuments())
                .isZero();
    }

    @Test
    void takesOverALockWhoseHolderDiedAfterItExpired() {
        mongo.getCollection(MigrationRunner.LOCK_COLLECTION)
                .insertOne(new Document("_id", MigrationRunner.LOCK_ID)
                        .append("owner", "dead-node")
                        .append("expiresAt", new java.util.Date(System.currentTimeMillis() - 1_000)));

        runner("node-a", recording("001-a")).migrate();

        assertThat(applied).containsExactly("001-a");
    }

    @Test
    void givesUpWhenAnotherReplicaHoldsTheLockPastTheWaitTimeout() {
        mongo.getCollection(MigrationRunner.LOCK_COLLECTION)
                .insertOne(new Document("_id", MigrationRunner.LOCK_ID)
                        .append("owner", "busy-node")
                        .append("expiresAt", new java.util.Date(System.currentTimeMillis() + 60_000)));

        assertThatThrownBy(() -> runner("node-a", recording("001-a")).migrate())
                .isInstanceOf(MigrationException.class)
                .hasMessageContaining("busy-node");
        assertThat(applied).isEmpty();
    }

    @Test
    void rejectsDuplicateMigrationIds() {
        assertThatThrownBy(() -> runner("node-a", recording("001-a"), recording("001-a")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("001-a");
    }

    @Test
    void ensureValidatorReplacesTheValidatorOfAnExistingCollection() {
        mongo.createCollection("things");
        mongo.insert(new Document("n", 1), "things");

        MongoSchema.ensureValidator(mongo, "things", Document.parse("{required: ['name']}"));
        assertThatThrownBy(() -> mongo.insert(new Document("n", 2), "things"))
                .hasMessageContaining("Document failed validation");

        MongoSchema.ensureValidator(mongo, "things", Document.parse("{required: ['n']}"));
        mongo.insert(new Document("n", 3), "things");
        assertThat(mongo.getCollection("things").countDocuments()).isEqualTo(2);
    }

    private MigrationRunner runner(String node, Migration... migrations) {
        return new MigrationRunner(
                mongo, List.of(migrations), node, Duration.ofMinutes(5), Duration.ofMillis(50), Duration.ofSeconds(2));
    }

    private Migration recording(String id) {
        return migration(id, m -> applied.add(id));
    }

    private static Migration counting(String id, Map<String, AtomicInteger> counts, Duration work) {
        return migration(id, m -> {
            counts.computeIfAbsent(id, k -> new AtomicInteger()).incrementAndGet();
            try {
                Thread.sleep(work);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
    }

    private static Migration migration(String id, java.util.function.Consumer<MongoTemplate> body) {
        return new Migration() {
            @Override
            public String id() {
                return id;
            }

            @Override
            public void apply(MongoTemplate mongo) {
                body.accept(mongo);
            }
        };
    }

    private List<String> recordedIds() {
        return mongo.find(new Query(), Document.class, MigrationRunner.APPLIED_COLLECTION).stream()
                .map(d -> d.getString("_id"))
                .toList();
    }
}
