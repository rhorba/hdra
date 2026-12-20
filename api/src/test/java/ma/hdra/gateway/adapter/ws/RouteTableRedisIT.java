package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;

/** Story 4.3: at most {@code max-sockets-per-user} live devices per user across all nodes, claimed atomically. */
@Testcontainers
class RouteTableRedisIT {

    /** The image TestcontainersConfiguration and compose use; no Spring context needed for two route tables. */
    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);

    final LettuceConnectionFactory connections = connect();
    final StringRedisTemplate redis = new StringRedisTemplate(connections);
    final RouteTable nodeA = routes("node-a", Duration.ofSeconds(60));
    final RouteTable nodeB = routes("node-b", Duration.ofSeconds(60));

    static LettuceConnectionFactory connect() {
        var factory = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
        factory.afterPropertiesSet();
        factory.start();
        return factory;
    }

    RouteTable routes(String nodeId, Duration ttl) {
        return new RouteTable(
                redis,
                nodeId,
                new GatewayProperties(List.of(), Duration.ofSeconds(5), ttl, ttl, 5, Duration.ofSeconds(1)));
    }

    @AfterEach
    void stop() {
        connections.destroy();
    }

    @Test
    void aSixthDeviceIsRefusedOnAnyNodeAndWritesNothing() {
        for (int i = 1; i <= 5; i++) {
            assertThat((i % 2 == 0 ? nodeA : nodeB).claim("cap-u", "d" + i)).isTrue();
        }

        assertThat(nodeA.claim("cap-u", "d6")).isFalse();
        assertThat(nodeB.claim("cap-u", "d6")).isFalse();

        assertThat(redis.opsForHash().keys(RouteTable.key("cap-u"))).hasSize(5).doesNotContain("d6");
    }

    @Test
    void aDeviceAlreadyRoutedIsNeverRefusedEvenAtTheCap() {
        for (int i = 1; i <= 5; i++) {
            assertThat(nodeA.claim("cap-re", "d" + i)).isTrue();
        }

        // A reconnect of d3, here through the other node, takes its route over.
        assertThat(nodeB.claim("cap-re", "d3")).isTrue();

        assertThat(redis.opsForHash().get(RouteTable.key("cap-re"), "d3")).isEqualTo("node-b");
        assertThat(redis.opsForHash().size(RouteTable.key("cap-re"))).isEqualTo(5);
    }

    @Test
    void anExpiredDeviceFreesItsSlot() throws Exception {
        var shortLived = routes("node-s", Duration.ofSeconds(1));
        for (int i = 1; i <= 5; i++) {
            assertThat((i == 1 ? shortLived : nodeA).claim("cap-exp", "d" + i)).isTrue();
        }
        assertThat(nodeA.claim("cap-exp", "d6")).isFalse();

        Thread.sleep(1_200); // d1's route outlives its TTL

        assertThat(nodeA.claim("cap-exp", "d6")).isTrue();
        assertThat(redis.opsForHash().keys(RouteTable.key("cap-exp")))
                .containsExactlyInAnyOrder("d2", "d3", "d4", "d5", "d6");
    }

    @Test
    void concurrentSixthDevicesCannotBothGetIn() throws Exception {
        for (int i = 1; i <= 4; i++) {
            assertThat(nodeA.claim("cap-race", "d" + i)).isTrue();
        }
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(8);
        try {
            var claims = new ArrayList<Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                var node = i % 2 == 0 ? nodeA : nodeB;
                var device = "new-" + i;
                Callable<Boolean> claim = () -> {
                    start.await();
                    return node.claim("cap-race", device);
                };
                claims.add(pool.submit(claim));
            }
            start.countDown();
            int won = 0;
            for (var claim : claims) {
                won += claim.get() ? 1 : 0;
            }

            assertThat(won).isEqualTo(1);
            assertThat(redis.opsForHash().size(RouteTable.key("cap-race"))).isEqualTo(5);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void aPingRefreshesTheRouteWithoutTheCap() {
        for (int i = 1; i <= 5; i++) {
            assertThat(nodeA.claim("cap-ping", "d" + i)).isTrue();
        }

        // assign is the ping path: it never refuses, so a live socket is never closed over the cap.
        nodeB.assign("cap-ping", "d2");

        assertThat(redis.opsForHash().get(RouteTable.key("cap-ping"), "d2")).isEqualTo("node-b");
    }
}
