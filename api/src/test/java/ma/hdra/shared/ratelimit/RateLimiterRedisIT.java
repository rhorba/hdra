package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.lettuce.core.RedisClient;
import io.lettuce.core.RedisURI;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Story 4.3: two nodes over one Redis share each user's allowance (security doc: burst 20, 120 a minute). */
@Testcontainers
class RateLimiterRedisIT {

    /** The image TestcontainersConfiguration and compose use; no Spring context needed for two limiters. */
    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);

    static final RateLimitProperties PROPERTIES = new RateLimitProperties(Map.of(
            "send", new RateLimitProperties.Limit(20, 120, 1), "search", new RateLimitProperties.Limit(20, 120, 1)));

    final LettuceRemoteBuckets redisA = buckets(uri());
    final LettuceRemoteBuckets redisB = buckets(uri());
    final RateLimiter nodeA = new RateLimiter(PROPERTIES, redisA, new SimpleMeterRegistry());
    final RateLimiter nodeB = new RateLimiter(PROPERTIES, redisB, new SimpleMeterRegistry());

    static RedisURI uri() {
        return RedisURI.create(REDIS.getHost(), REDIS.getMappedPort(6379));
    }

    /** Started and connected, as the bean is shortly after startup. */
    static LettuceRemoteBuckets buckets(RedisURI uri) {
        var buckets = new LettuceRemoteBuckets(uri, null, RateLimitConfig.REDIS_TIMEOUT);
        buckets.start();
        awaitConnected(buckets);
        return buckets;
    }

    static void awaitConnected(LettuceRemoteBuckets buckets) {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (!buckets.isConnected()) {
            assertThat(System.nanoTime() - deadline).as("connected within 10 s").isNegative();
            Thread.onSpinWait();
        }
    }

    @AfterEach
    void stop() {
        nodeA.destroy();
        nodeB.destroy();
        redisA.close();
        redisB.close();
    }

    @Test
    void twoNodesShareOneAllowance() {
        int allowed = 0;
        for (int i = 0; i < 20; i++) {
            if ((i % 2 == 0 ? nodeA : nodeB).tryAcquire("send", "shared-u").allowed()) {
                allowed++;
            }
        }

        var twentyFirst = nodeB.tryAcquire("send", "shared-u");

        assertThat(allowed).isEqualTo(20);
        assertThat(twentyFirst.allowed()).isFalse();
        assertThat(twentyFirst.retryAfter()).isPositive();
        assertThat(nodeA.fallbacks() + nodeB.fallbacks()).isZero();
    }

    @Test
    void usersAndScopesAreIndependent() {
        for (int i = 0; i < 20; i++) {
            nodeA.tryAcquire("send", "busy-u");
        }

        assertThat(nodeB.tryAcquire("send", "busy-u").allowed()).isFalse();
        assertThat(nodeB.tryAcquire("send", "other-u").allowed()).isTrue();
        assertThat(nodeB.tryAcquire("search", "busy-u").allowed()).isTrue();
    }

    @Test
    void aDrainedBucketAllowsOneMoreAfterHalfASecond() throws InterruptedException {
        for (int i = 0; i < 20; i++) {
            nodeA.tryAcquire("send", "refill-u");
        }
        var denied = nodeB.tryAcquire("send", "refill-u");
        assertThat(denied.allowed()).isFalse();

        Thread.sleep(denied.retryAfter().plusMillis(50).toMillis()); // 2 a second: at most 500 ms

        assertThat(denied.retryAfter()).isLessThanOrEqualTo(Duration.ofMillis(500));
        assertThat(nodeB.tryAcquire("send", "refill-u").allowed()).isTrue();
        assertThat(nodeA.tryAcquire("send", "refill-u").allowed()).isFalse();
    }

    @Test
    void anIdleUsersKeyExpires() {
        nodeA.tryAcquire("send", "idle-u");

        var client = RedisClient.create(uri());
        try (var connection = client.connect()) {
            // One token back at 2 a second is 0.5 s to full, plus the 10 s margin.
            assertThat(connection.sync().pttl("hdra:rl:send:idle-u")).isBetween(1L, 11_000L);
        } finally {
            client.shutdown();
        }
    }

    @Test
    void anUnreachableRedisFallsBackToThisNodeQuickly() {
        var unreachable =
                new LettuceRemoteBuckets(RedisURI.create(REDIS.getHost(), 1), null, RateLimitConfig.REDIS_TIMEOUT);
        unreachable.start();
        var node = new RateLimiter(PROPERTIES, unreachable, new SimpleMeterRegistry());
        try {
            long start = System.nanoTime();
            int allowed = 0;
            for (int i = 0; i < 25; i++) {
                if (node.tryAcquire("send", "down-u").allowed()) {
                    allowed++;
                }
            }

            assertThat(allowed).isEqualTo(20);
            assertThat(node.fallbacks()).isEqualTo(25);
            // Requests never wait on a connect: it runs in the background.
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(500));
        } finally {
            node.destroy();
            unreachable.close();
        }
    }

    @Test
    void aColdStartFallsBackAtOnceThenUsesRedisOnceConnected() {
        var cold = new LettuceRemoteBuckets(uri(), null, RateLimitConfig.REDIS_TIMEOUT);
        var node = new RateLimiter(PROPERTIES, cold, new SimpleMeterRegistry());
        try {
            // Not started: the first request starts the connect in the background and is judged on this node.
            assertThat(node.tryAcquire("send", "cold-u").allowed()).isTrue();
            assertThat(node.fallbacks()).isEqualTo(1);

            awaitConnected(cold);
            assertThat(node.tryAcquire("send", "cold-u").allowed()).isTrue();
            assertThat(node.fallbacks()).isEqualTo(1);
        } finally {
            node.destroy();
            cold.close();
        }
    }

    @Test
    void aHigherVersionReplacesTheLiveConfigurationAndALowerOneDoesNotRevertIt() {
        var v2 = new RateLimitProperties(Map.of("send", new RateLimitProperties.Limit(40, 120, 2)));
        var redisC = buckets(uri());
        var nodeC = new RateLimiter(v2, redisC, new SimpleMeterRegistry());
        try {
            // Created under version 1 (burst 20): 19 left.
            assertThat(nodeA.tryAcquire("send", "cfg-u").allowed()).isTrue();
            // Version 2 (burst 40) replaces it, tokens kept in proportion: 19 of 20 becomes 38 of 40, then 37.
            assertThat(nodeC.tryAcquire("send", "cfg-u").allowed()).isTrue();

            // nodeA is still on version 1 but does not put the key back to burst 20: it drains about 37, not 19.
            long allowed = 0;
            for (int i = 0; i < 45; i++) {
                if (nodeA.tryAcquire("send", "cfg-u").allowed()) {
                    allowed++;
                }
            }
            assertThat(allowed).isBetween(36L, 39L);
        } finally {
            nodeC.destroy();
            redisC.close();
        }
    }
}
