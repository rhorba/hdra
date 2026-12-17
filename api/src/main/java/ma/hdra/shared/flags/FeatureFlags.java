package ma.hdra.shared.flags;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Story 5.1: is a flag on for a user? Off when unknown or disabled; on for allow-listed users; otherwise on when the
 * user's bucket (0..99, a hash of flag and user id) is below the flag's percent. The same user stays in or out of a
 * rollout as it grows, and each flag picks its own cohort.
 *
 * <p>Flags come from an in-memory snapshot, reloaded once it is older than the TTL or after {@link #invalidate()}. One
 * caller reloads while the others keep reading the current snapshot; only callers that have no snapshot yet wait. When
 * a reload fails the last flags stay in force (none loaded yet: every flag is off) and the next attempt waits
 * {@link #RETRY_AFTER}; a WARN is logged at most once per {@link #WARN_EVERY} and {@code hdra.flags.reload.failures}
 * counts every failure. Callers never see the store's exceptions.
 */
public class FeatureFlags {

    static final Duration RETRY_AFTER = Duration.ofSeconds(5);
    static final Duration WARN_EVERY = Duration.ofMinutes(1);
    /** Reloads in a row when {@link #invalidate()} keeps landing mid-load; the result stays stale after that. */
    static final int MAX_RELOADS = 3;

    private static final Logger log = LoggerFactory.getLogger(FeatureFlags.class);

    /**
     * An immutable view of the flags.
     *
     * @param staleAt when the next read must reload (TTL after a load, {@link #RETRY_AFTER} after a failure)
     * @param generation the {@link #generation} the load started at; an {@link #invalidate()} since makes it stale
     */
    private record Snapshot(Map<String, FeatureFlag> flags, Instant staleAt, long generation) {}

    private final FlagStore store;
    private final Clock clock;
    private final Duration ttl;
    private final Counter failures;
    private final ReentrantLock reload = new ReentrantLock();
    private final AtomicLong generation = new AtomicLong();
    private final AtomicLong nextWarnAt = new AtomicLong(Long.MIN_VALUE);
    private volatile Snapshot snapshot;

    FeatureFlags(FlagStore store, Clock clock, Duration ttl, MeterRegistry meters) {
        this.store = store;
        this.clock = clock;
        this.ttl = ttl;
        this.failures = Counter.builder("hdra.flags.reload.failures")
                .description("Feature flag reloads that failed; the last flags stayed in force")
                .register(meters);
    }

    /** Whether {@code flag} is on for {@code userId}; off when either is {@code null}. */
    public boolean isOn(String flag, String userId) {
        if (flag == null || userId == null) {
            return false;
        }
        return isOn(flags().get(flag), userId);
    }

    /** The names of every flag on for {@code userId}, sorted; empty for {@code null}. */
    public SortedSet<String> enabledFor(String userId) {
        if (userId == null) {
            return Collections.emptySortedSet();
        }
        return flags().values().stream()
                .filter(f -> isOn(f, userId))
                .map(FeatureFlag::name)
                .collect(Collectors.toCollection(TreeSet::new));
    }

    /** Marks the snapshot stale (a flag changed), so the next read reloads; reads until then keep the old flags. */
    public void invalidate() {
        generation.incrementAndGet();
    }

    private static boolean isOn(FeatureFlag f, String userId) {
        if (f == null || !f.enabled()) {
            return false;
        }
        return f.allowUsers().contains(userId) || bucket(f.name(), userId) < f.percent();
    }

    /** 0..99: the first four bytes of SHA-256(flag ":" userId), unsigned, mod 100. */
    static int bucket(String flag, String userId) {
        byte[] hash = sha256().digest((flag + ":" + userId).getBytes(StandardCharsets.UTF_8));
        return (int) (Integer.toUnsignedLong(ByteBuffer.wrap(hash).getInt()) % 100);
    }

    private Map<String, FeatureFlag> flags() {
        var current = snapshot;
        if (current != null && !isStale(current)) {
            return current.flags();
        }
        if (current == null) {
            reload.lock(); // nothing to serve yet: wait for the first load
        } else if (!reload.tryLock()) {
            return current.flags(); // another caller is reloading
        }
        try {
            current = snapshot;
            if (current != null && !isStale(current)) {
                return current.flags(); // reloaded while this caller waited
            }
            return reloadHoldingLock(current).flags();
        } finally {
            reload.unlock();
        }
    }

    private boolean isStale(Snapshot s) {
        return s.generation() != generation.get() || !clock.instant().isBefore(s.staleAt());
    }

    private Snapshot reloadHoldingLock(Snapshot previous) {
        Snapshot next = null;
        for (int i = 0; i < MAX_RELOADS; i++) {
            long startedAt = generation.get();
            var now = clock.instant();
            try {
                var loaded = store.findAll().stream()
                        .collect(Collectors.toUnmodifiableMap(FeatureFlag::name, Function.identity()));
                next = new Snapshot(loaded, now.plus(ttl), startedAt);
            } catch (RuntimeException e) {
                failures.increment();
                // Read the clock again: a driver timeout can take ~30s, and the retry delay counts from the failure.
                var failedAt = clock.instant();
                warn(failedAt, e);
                // Keep the last flags; this generation stays current, so an invalidate after this still reloads.
                next = new Snapshot(
                        previous == null ? Map.of() : previous.flags(), failedAt.plus(RETRY_AFTER), startedAt);
                break;
            }
            if (generation.get() == startedAt) {
                break; // no invalidate while loading
            }
        }
        // After MAX_RELOADS the last load is published with its (old) generation: newer than before, still stale.
        snapshot = next;
        return next;
    }

    private void warn(Instant now, RuntimeException e) {
        long millis = now.toEpochMilli();
        long due = nextWarnAt.get();
        if (millis >= due && nextWarnAt.compareAndSet(due, millis + WARN_EVERY.toMillis())) {
            log.warn(
                    "Feature flags could not be reloaded ({}: {}); serving the last flags, retrying in {}",
                    e.getClass().getSimpleName(),
                    e.getMessage(),
                    RETRY_AFTER);
        }
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }
}
