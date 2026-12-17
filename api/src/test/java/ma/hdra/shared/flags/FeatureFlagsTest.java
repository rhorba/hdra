package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Story 5.1: flags gate features per user, by allow-list or a stable percentage bucket. */
@ExtendWith(OutputCaptureExtension.class)
class FeatureFlagsTest {

    static final Instant T0 = Instant.parse("2026-12-17T10:00:00Z");
    static final Duration TTL = Duration.ofSeconds(30);

    /**
     * Serves whatever {@link #flags} holds when called, counts loads, and can fail like an unreachable Mongo or hold a
     * load open until released.
     */
    static class FakeStore implements FlagStore {
        volatile List<FeatureFlag> flags = new ArrayList<>();
        final AtomicInteger loads = new AtomicInteger();
        volatile RuntimeException failure;
        volatile CountDownLatch entered;
        volatile CountDownLatch release;
        volatile Runnable duringLoad = () -> {};

        @Override
        public List<FeatureFlag> findAll() {
            loads.incrementAndGet();
            duringLoad.run();
            var served = List.copyOf(flags);
            var hold = release;
            if (hold != null) {
                release = null; // only the first load waits
                entered.countDown();
                try {
                    hold.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
            if (failure != null) {
                throw failure;
            }
            return served;
        }

        @Override
        public void save(FeatureFlag flag) {
            var next = new ArrayList<>(flags);
            next.removeIf(f -> f.name().equals(flag.name()));
            next.add(flag);
            flags = next;
        }

        void holdNextLoad() {
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
        }
    }

    /** A clock the test moves by hand. */
    static class MutableClock extends Clock {
        volatile Instant now = T0;

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    final FakeStore store = new FakeStore();
    final MutableClock clock = new MutableClock();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final FeatureFlags flags = new FeatureFlags(store, clock, TTL, meters);

    static FeatureFlag flag(String name, boolean enabled, int percent, String... allowUsers) {
        return new FeatureFlag(name, enabled, percent, Set.of(allowUsers), T0);
    }

    static List<String> users(int n) {
        return IntStream.range(0, n).mapToObj(i -> "user-" + i).toList();
    }

    void serve(FeatureFlag... served) {
        store.flags = List.of(served);
    }

    double reloadFailures() {
        return meters.counter("hdra.flags.reload.failures").count();
    }

    @Test
    void unknownFlagIsOff() {
        assertThat(flags.isOn("nope", "amina")).isFalse();
    }

    @Test
    void nullFlagOrUserIsOff() {
        serve(flag("ai-summary", true, 100));

        assertThat(flags.isOn(null, "amina")).isFalse();
        assertThat(flags.isOn("ai-summary", null)).isFalse();
        assertThat(flags.enabledFor(null)).isEmpty();
    }

    @Test
    void zeroPercentSelectsNobody() {
        serve(flag("ai-summary", true, 0));

        assertThat(users(1000)).noneMatch(u -> flags.isOn("ai-summary", u));
    }

    @Test
    void hundredPercentSelectsEveryone() {
        serve(flag("ai-summary", true, 100));

        assertThat(users(1000)).allMatch(u -> flags.isOn("ai-summary", u));
    }

    @Test
    void sameUserGetsTheSameAnswerEveryTime() {
        serve(flag("ai-summary", true, 50));
        var first = users(200).stream().map(u -> flags.isOn("ai-summary", u)).toList();

        var again = users(200).stream().map(u -> flags.isOn("ai-summary", u)).toList();

        assertThat(again).isEqualTo(first);
    }

    @Test
    void bucketIsTheFirstFourHashBytesAsUnsignedModHundred() {
        // SHA-256("f:u") starts 8b2c4b3c: 2334935868 unsigned (negative as a signed int), mod 100 = 68.
        assertThat(FeatureFlags.bucket("f", "u")).isEqualTo(68);
        // SHA-256("ai-summary:amina") starts d5c8994d: 3586693453, mod 100 = 53.
        assertThat(FeatureFlags.bucket("ai-summary", "amina")).isEqualTo(53);
        assertThat(IntStream.range(0, 10_000).map(i -> FeatureFlags.bucket("f", "u" + i)))
                .allMatch(b -> b >= 0 && b < 100);
    }

    @Test
    void thirtyPercentSelectsAboutThirtyPercentOfRandomUsers() {
        serve(flag("ai-summary", true, 30));

        long on = IntStream.range(0, 10_000)
                .mapToObj(i -> UUID.randomUUID().toString())
                .filter(u -> flags.isOn("ai-summary", u))
                .count();

        assertThat(on).isBetween(2_800L, 3_200L);
    }

    @Test
    void differentFlagsAtFiftyPercentPickIndependentCohorts() {
        serve(flag("ai-summary", true, 50), flag("new-frames", true, 50));

        var a = new HashSet<>(
                users(10_000).stream().filter(u -> flags.isOn("ai-summary", u)).toList());
        long both = users(10_000).stream()
                .filter(u -> flags.isOn("new-frames", u))
                .filter(a::contains)
                .count();

        // Independent halves overlap on about a quarter of users; identical cohorts would overlap on half.
        assertThat(both).isBetween(2_000L, 3_000L);
    }

    @Test
    void allowListedUserIsOnWhateverThePercent() {
        serve(flag("ai-summary", true, 0, "amina"));

        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        assertThat(flags.isOn("ai-summary", "youssef")).isFalse();
    }

    @Test
    void disabledFlagIsOffEvenForAllowListedUsers() {
        serve(flag("ai-summary", false, 100, "amina"));

        assertThat(flags.isOn("ai-summary", "amina")).isFalse();
        assertThat(flags.isOn("ai-summary", "youssef")).isFalse();
    }

    @Test
    void enabledForListsTheFlagsOnForAUserSorted() {
        serve(
                flag("zeta", true, 100),
                flag("alpha", true, 0, "amina"),
                flag("off", false, 100, "amina"),
                flag("nobody", true, 0));

        assertThat(flags.enabledFor("amina")).containsExactly("alpha", "zeta");
        assertThat(flags.enabledFor("youssef")).containsExactly("zeta");
    }

    @Test
    void reusesTheSnapshotWithinTheTtlAndReloadsAfter() {
        serve(flag("ai-summary", true, 100));
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        serve();

        clock.now = T0.plus(TTL).minusMillis(1);
        assertThat(flags.isOn("ai-summary", "amina")).as("cached").isTrue();
        assertThat(store.loads).hasValue(1);

        clock.now = T0.plus(TTL);
        assertThat(flags.isOn("ai-summary", "amina")).as("reloaded").isFalse();
        assertThat(store.loads).hasValue(2);
    }

    @Test
    void invalidateForcesAReloadOnTheNextRead() {
        serve(flag("ai-summary", true, 100));
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        serve();

        flags.invalidate();

        assertThat(flags.isOn("ai-summary", "amina")).isFalse();
        assertThat(store.loads).hasValue(2);
    }

    @Test
    void aFailedReloadKeepsTheLastFlagsAndRetriesAfterADelay(CapturedOutput output) {
        serve(flag("ai-summary", true, 100));
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        store.failure = new IllegalStateException("Timed out after 30000 ms while waiting for a server");
        clock.now = T0.plus(TTL);

        assertThat(flags.isOn("ai-summary", "amina")).as("stale but served").isTrue();
        assertThat(store.loads).hasValue(2);
        assertThat(reloadFailures()).isEqualTo(1);

        clock.now = clock.now.plus(FeatureFlags.RETRY_AFTER).minusMillis(1);
        assertThat(flags.enabledFor("amina")).containsExactly("ai-summary");
        assertThat(store.loads).as("no retry before the delay").hasValue(2);

        store.failure = null;
        serve();
        clock.now = clock.now.plusMillis(1);
        assertThat(flags.isOn("ai-summary", "amina")).as("retried").isFalse();
        assertThat(store.loads).hasValue(3);
        assertThat(output).containsOnlyOnce("Feature flags could not be reloaded");
    }

    @Test
    void theRetryDelayCountsFromWhenASlowReloadFails() {
        serve(flag("ai-summary", true, 100));
        flags.isOn("ai-summary", "amina");
        store.failure = new IllegalStateException("Timed out after 30000 ms while waiting for a server");
        store.duringLoad = () -> clock.now = clock.now.plusSeconds(30); // driver server-selection timeout
        clock.now = T0.plus(TTL);

        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        assertThat(store.loads).hasValue(2);

        store.duringLoad = () -> {};
        clock.now = clock.now.plus(FeatureFlags.RETRY_AFTER).minusMillis(1);
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        assertThat(store.loads).as("no back-to-back retry after a slow failure").hasValue(2);
    }

    @Test
    void neverLoadedAndFailingMeansEveryFlagOff() {
        store.failure = new IllegalStateException("Mongo down");

        assertThat(flags.isOn("ai-summary", "amina")).isFalse();
        assertThat(flags.enabledFor("amina")).isEmpty();
        assertThat(store.loads).as("one attempt, then wait").hasValue(1);
    }

    @Test
    void warnsAtMostOncePerIntervalWhileReloadsKeepFailing(CapturedOutput output) {
        store.failure = new IllegalStateException("Mongo down");
        for (int i = 0; i < 5; i++) {
            flags.isOn("ai-summary", "amina");
            clock.now = clock.now.plus(FeatureFlags.RETRY_AFTER);
        }
        assertThat(reloadFailures()).isEqualTo(5);
        assertThat(output).containsOnlyOnce("Feature flags could not be reloaded");

        clock.now = clock.now.plus(FeatureFlags.WARN_EVERY);
        flags.isOn("ai-summary", "amina");
        assertThat(output.getOut().split("Feature flags could not be reloaded", -1))
                .hasSize(3);
    }

    @Test
    void anInvalidateDuringAReloadIsNotLost() throws Exception {
        serve(flag("ai-summary", true, 100));
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        store.holdNextLoad();
        var release = store.release;
        clock.now = T0.plus(TTL);

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            Future<Boolean> reloading = pool.submit(() -> flags.isOn("ai-summary", "amina"));
            assertThat(store.entered.await(5, TimeUnit.SECONDS)).isTrue();
            serve(); // the flag is deleted while the old list is in flight
            flags.invalidate();
            release.countDown();
            reloading.get(5, TimeUnit.SECONDS);
        }

        assertThat(flags.isOn("ai-summary", "amina")).isFalse();
        assertThat(store.loads).as("initial, held, again after invalidate").hasValue(3);
    }

    @Test
    void anExpiredSnapshotIsReloadedOnceWhileOthersServeIt() throws Exception {
        serve(flag("ai-summary", true, 100));
        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        store.holdNextLoad();
        var release = store.release;
        clock.now = T0.plus(TTL);

        var results = readConcurrently(50, () -> {
            assertThat(store.entered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
        });

        assertThat(results).allMatch(on -> on);
        assertThat(store.loads).hasValue(2);
    }

    @Test
    void callersWithNoSnapshotWaitForTheFirstLoad() throws Exception {
        serve(flag("ai-summary", true, 100));
        store.holdNextLoad();
        var release = store.release;

        var results = readConcurrently(50, () -> {
            assertThat(store.entered.await(5, TimeUnit.SECONDS)).isTrue();
            release.countDown();
        });

        assertThat(results).allMatch(on -> on);
        assertThat(store.loads).hasValue(1);
    }

    interface Step {
        void run() throws Exception;
    }

    /** {@code threads} readers start together; {@code meanwhile} runs while they read. */
    List<Boolean> readConcurrently(int threads, Step meanwhile) throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Boolean>> reads = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                reads.add(pool.submit(() -> {
                    start.await();
                    return flags.isOn("ai-summary", "amina");
                }));
            }
            start.countDown();
            meanwhile.run();
            List<Boolean> results = new ArrayList<>();
            for (var read : reads) {
                results.add(read.get(10, TimeUnit.SECONDS));
            }
            return results;
        }
    }

    @Test
    void flagCopiesItsAllowList() {
        var mutable = new HashSet<>(Set.of("amina"));
        var flag = new FeatureFlag("f", true, 0, mutable, T0);
        mutable.add("youssef");

        assertThat(flag.allowUsers()).containsExactly("amina");
    }
}
