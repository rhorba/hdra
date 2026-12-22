package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.lettuce.core.RedisCommandTimeoutException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Story 4.3: named per-user limits, judged in Redis and on this node while Redis fails. */
@ExtendWith(OutputCaptureExtension.class)
class RateLimiterTest {

    static final RateLimitProperties PROPERTIES = new RateLimitProperties(
            Map.of("send", new RateLimitProperties.Limit(3, 120, 1), "slow", new RateLimitProperties.Limit(1, 1, 1)));

    /** Stands in for Redis: real buckets in a map, or failing like an unreachable server while {@link #down}. */
    static class FakeRedis implements RemoteBuckets {
        final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
        volatile boolean down;
        int calls;
        long lastVersion;

        @Override
        public ConsumptionProbe tryConsume(String key, BucketConfiguration configuration, long version) {
            calls++;
            lastVersion = version;
            if (down) {
                throw new RedisCommandTimeoutException("Command timed out after 300 millisecond(s) on redis-host:6379");
            }
            return buckets.computeIfAbsent(
                            key,
                            k -> Bucket.builder()
                                    .addLimit(configuration.getBandwidths()[0])
                                    .build())
                    .tryConsumeAndReturnRemaining(1);
        }
    }

    final FakeRedis redis = new FakeRedis();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final AtomicLong now = new AtomicLong();
    final RateLimiter limiter = new RateLimiter(PROPERTIES, redis, meters, now::get);

    @AfterEach
    void stop() {
        limiter.destroy();
    }

    long allowed(String scope, String userId, int attempts) {
        return IntStream.range(0, attempts)
                .filter(i -> limiter.tryAcquire(scope, userId).allowed())
                .count();
    }

    @Test
    void allowsTheBurstThenDeniesWithATimeToWait() {
        assertThat(allowed("send", "u-1", 3)).isEqualTo(3);

        var denied = limiter.tryAcquire("send", "u-1");

        assertThat(denied.allowed()).isFalse();
        // 120 a minute is one every 500 ms.
        assertThat(denied.retryAfter()).isPositive().isLessThanOrEqualTo(Duration.ofMillis(500));
        assertThat(redis.buckets).containsOnlyKeys("hdra:rl:send:u-1");
    }

    @Test
    void anAllowedRequestHasNothingToWait() {
        assertThat(limiter.tryAcquire("send", "u-1")).isEqualTo(new RateLimiter.Decision(true, Duration.ZERO));
    }

    @Test
    void usersAndScopesHaveTheirOwnBuckets() {
        allowed("send", "u-1", 3);

        assertThat(limiter.tryAcquire("send", "u-2").allowed()).isTrue();
        assertThat(limiter.tryAcquire("slow", "u-1").allowed()).isTrue();
        assertThat(limiter.tryAcquire("slow", "u-1").allowed()).isFalse();
    }

    @Test
    void passesTheScopesConfigurationVersionToRedis() {
        var versioned = new RateLimiter(
                new RateLimitProperties(Map.of("send", new RateLimitProperties.Limit(3, 120, 7))), redis, meters);
        try {
            versioned.tryAcquire("send", "u-1");

            assertThat(redis.lastVersion).isEqualTo(7);
        } finally {
            versioned.destroy();
        }
    }

    @Test
    void anUnknownScopeIsAProgrammingError() {
        assertThatThrownBy(() -> limiter.tryAcquire("nope", "u-1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nope");
    }

    @Test
    void whileRedisFailsThisNodeStillLimitsAndCountsEachFallback() {
        redis.down = true;

        assertThat(allowed("send", "u-1", 5)).isEqualTo(3);
        assertThat(limiter.tryAcquire("send", "u-1").retryAfter()).isPositive();
        assertThat(limiter.fallbacks()).isEqualTo(6);
        assertThat(meters.get("hdra.ratelimit.fallback").counter().count()).isEqualTo(6);
        assertThat(limiter.isTrackedLocally("send", "u-1")).isTrue();
    }

    /** Story 6.3. */
    @Test
    void everyConfiguredScopeHasARejectionSeriesFromTheStart() {
        assertThat(rejections("send")).isZero();
        assertThat(rejections("slow")).isZero();
    }

    @Test
    void eachDeniedRequestIsOneRejectionOfItsScopeWhoeverDecided() {
        allowed("send", "u-1", 3);
        assertThat(rejections("send")).as("allowed requests").isZero();

        allowed("send", "u-1", 2);
        assertThat(rejections("send")).as("denied by Redis").isEqualTo(2);

        redis.down = true;
        allowed("send", "u-1", 4);
        assertThat(rejections("send")).as("one more, denied by this node").isEqualTo(3);
        assertThat(rejections("slow")).isZero();
        assertThat(meters.find("ratelimit.rejections").counters())
                .allSatisfy(counter -> assertThat(counter.getId().getTags())
                        .extracting(tag -> tag.getKey())
                        .containsExactly("scope"));
    }

    private double rejections(String scope) {
        return meters.get("ratelimit.rejections").tag("scope", scope).counter().count();
    }

    @Test
    void warnsAtMostOncePerMinuteWithoutUserIds(CapturedOutput output) {
        redis.down = true;

        allowed("send", "secret-user", 5);
        now.addAndGet(Duration.ofSeconds(59).toNanos());
        limiter.tryAcquire("send", "secret-user");

        assertThat(output.getOut().lines().filter(line -> line.contains("WARN")))
                .hasSize(1);
        assertThat(output.getOut())
                .contains("RedisCommandTimeoutException", "redis-host:6379", "scope send")
                .doesNotContain("secret-user");

        // Past the minute and past the circuit's 5 s pause (opened again at 59 s), so Redis is asked and fails.
        now.addAndGet(Duration.ofSeconds(6).toNanos());
        limiter.tryAcquire("send", "secret-user");
        assertThat(output.getOut().lines().filter(line -> line.contains("WARN")))
                .hasSize(2);
    }

    @Test
    void goesBackToRedisAsSoonAsItAnswers() {
        redis.down = true;
        limiter.tryAcquire("send", "u-1");

        redis.down = false;
        var callsBefore = redis.calls;

        assertThat(allowed("send", "u-1", 4)).isEqualTo(3);
        assertThat(redis.calls - callsBefore).isEqualTo(4);
        assertThat(limiter.fallbacks()).isEqualTo(1);
    }

    @Test
    void theSweepKeepsLocalBucketsStillRefilling() {
        redis.down = true;
        allowed("slow", "u-1", 1);

        limiter.sweep();

        assertThat(limiter.isTrackedLocally("slow", "u-1")).isTrue();
        assertThat(limiter.tryAcquire("slow", "u-1").allowed()).isFalse();
    }

    @Test
    void theSweepDropsLocalBucketsBackAtFullCapacity() throws InterruptedException {
        var fast = new RateLimiter(
                new RateLimitProperties(Map.of("fast", new RateLimitProperties.Limit(1, 60_000, 1))),
                (key, configuration, version) -> {
                    throw new IllegalStateException("redis down");
                },
                meters);
        try {
            fast.tryAcquire("fast", "u-1");
            Thread.sleep(50); // 60 000 a minute is one per millisecond

            fast.sweep();

            assertThat(fast.isTrackedLocally("fast", "u-1")).isFalse();
        } finally {
            fast.destroy();
        }
    }

    @Test
    void afterThreeFailuresInARowRedisIsSkippedForFiveSeconds() {
        redis.down = true;
        allowed("send", "u-1", 3);
        assertThat(redis.calls).isEqualTo(3);

        limiter.tryAcquire("send", "u-1");
        now.addAndGet(Duration.ofMillis(4_999).toNanos());
        limiter.tryAcquire("send", "u-1");
        assertThat(redis.calls).isEqualTo(3);
        assertThat(limiter.fallbacks()).isEqualTo(5);

        now.addAndGet(Duration.ofMillis(1).toNanos());
        limiter.tryAcquire("send", "u-1");
        assertThat(redis.calls).isEqualTo(4);
    }

    @Test
    void aSuccessClosesTheCircuitAndResetsTheCount() {
        redis.down = true;
        allowed("send", "u-1", 3);
        now.addAndGet(Duration.ofSeconds(5).toNanos());
        redis.down = false;

        assertThat(limiter.tryAcquire("send", "u-2").allowed()).isTrue();

        redis.down = true;
        allowed("send", "u-3", 2);
        assertThat(redis.calls).isEqualTo(6);
        // Two failures since the success: the next call still asks Redis.
        limiter.tryAcquire("send", "u-3");
        assertThat(redis.calls).isEqualTo(7);
    }

    @Test
    void logsOnceAtInfoWhenRedisAnswersAgain(CapturedOutput output) {
        redis.down = true;
        limiter.tryAcquire("send", "u-1");
        redis.down = false;

        allowed("send", "u-1", 2);

        assertThat(output.getOut().lines().filter(line -> line.contains("answer again")))
                .hasSize(1);
    }

    @Test
    void retryAfterSecondsRoundsUpAndIsAtLeastOneWhenDenied() {
        assertThat(new RateLimiter.Decision(false, Duration.ofMillis(1)).retryAfterSeconds())
                .isEqualTo(1);
        assertThat(new RateLimiter.Decision(false, Duration.ofNanos(1)).retryAfterSeconds())
                .isEqualTo(1);
        assertThat(new RateLimiter.Decision(false, Duration.ofMillis(1_001)).retryAfterSeconds())
                .isEqualTo(2);
        assertThat(new RateLimiter.Decision(false, Duration.ofSeconds(3)).retryAfterSeconds())
                .isEqualTo(3);
        assertThat(RateLimiter.Decision.ALLOWED.retryAfterSeconds()).isZero();
    }

    @Test
    void limitsMustBePositive() {
        assertThatThrownBy(() -> new RateLimitProperties.Limit(0, 120, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitProperties.Limit(20, -1, 1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new RateLimitProperties.Limit(20, 120, 0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(new RateLimitProperties(null).rateLimits()).isEmpty();
    }
}
