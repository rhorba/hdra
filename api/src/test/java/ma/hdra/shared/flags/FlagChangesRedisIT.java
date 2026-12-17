package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Story 5.1: two pods over one Mongo and one Redis, each caching flags for an hour. A save on pod A reaches pod B over
 * {@code hdra:flags:changed} in well under a second, not after the TTL. No Spring context: two pods' worth of beans.
 */
@Testcontainers
class FlagChangesRedisIT {

    static final Duration TTL = Duration.ofHours(1);
    static final Duration WAIT = Duration.ofSeconds(5);

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));

    /** The image TestcontainersConfiguration and compose use. */
    @Container
    static final GenericContainer<?> REDIS =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);

    /** One pod: its own cache, Redis connection and listener container, as FlagsConfig wires them. */
    static final class Pod implements AutoCloseable {

        final LettuceConnectionFactory connections;
        final StringRedisTemplate redis;
        final FeatureFlags flags;
        final FlagAdmin admin;
        final RedisMessageListenerContainer listener;

        Pod(MongoTemplate mongo) {
            connections = new LettuceConnectionFactory(
                    new RedisStandaloneConfiguration(REDIS.getHost(), REDIS.getMappedPort(6379)));
            connections.afterPropertiesSet();
            connections.start();
            redis = new StringRedisTemplate(connections);
            var store = new MongoFlagStore(mongo);
            flags = new FeatureFlags(store, Clock.systemUTC(), TTL, new SimpleMeterRegistry());
            admin = new FlagAdmin(store, flags, Clock.systemUTC(), new RedisFlagChanges(redis));
            listener = new RedisMessageListenerContainer();
            listener.setConnectionFactory(connections);
            listener.addMessageListener(new FlagChangeListener(flags), new ChannelTopic(RedisFlagChanges.CHANNEL));
            listener.afterPropertiesSet();
            listener.start();
        }

        @Override
        public void close() throws Exception {
            listener.stop();
            listener.destroy();
            connections.destroy();
        }
    }

    final MongoClient client = MongoClients.create(MONGO.getReplicaSetUrl());
    final MongoTemplate mongo = migrated(new MongoTemplate(client, "flag-changes-it"));
    final Pod podA = new Pod(mongo);
    final Pod podB = new Pod(mongo);

    static MongoTemplate migrated(MongoTemplate mongo) {
        mongo.getDb().drop();
        new M011FeatureFlagsCollection().apply(mongo);
        return mongo;
    }

    @AfterEach
    void stop() throws Exception {
        podA.close();
        podB.close();
        client.close();
    }

    @Test
    void aChangeOnOnePodIsSeenByTheOtherWellBeforeTheTtl() {
        awaitSubscribers(2);
        assertThat(podA.flags.isOn("ai-summary", "amina")).isFalse(); // both caches primed, for an hour
        assertThat(podB.flags.isOn("ai-summary", "amina")).isFalse();

        podA.admin.save("root", "ai-summary", true, 0, Set.of("amina"));

        assertThat(podA.flags.isOn("ai-summary", "amina")).as("pod A, at once").isTrue();
        await(() -> podB.flags.isOn("ai-summary", "amina"), "pod B within " + WAIT);
        assertThat(podB.flags.enabledFor("amina")).containsExactly("ai-summary");
    }

    @Test
    void theListenerKeepsWorkingAfterAPayloadItCannotUse() {
        awaitSubscribers(2);
        podA.redis.convertAndSend(RedisFlagChanges.CHANNEL, "\u0000not-a-flag￿");
        assertThat(podB.flags.isOn("ai-summary", "amina")).isFalse();

        podA.admin.save("root", "ai-summary", true, 0, Set.of("amina"));

        await(() -> podB.flags.isOn("ai-summary", "amina"), "pod B still listening");
    }

    /** Subscription is asynchronous; publish only once both pods' containers are subscribed. */
    void awaitSubscribers(long expected) {
        await(() -> subscribers() >= expected, expected + " subscribers on " + RedisFlagChanges.CHANNEL);
    }

    static long subscribers() {
        try {
            var out = REDIS.execInContainer("redis-cli", "PUBSUB", "NUMSUB", RedisFlagChanges.CHANNEL)
                    .getStdout()
                    .strip()
                    .split("\\R");
            return out.length == 2 ? Long.parseLong(out[1].strip()) : 0;
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    static void await(BooleanSupplier condition, String what) {
        long deadline = System.nanoTime() + WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime() - deadline).as(what).isNegative();
            try {
                Thread.sleep(20);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }
}
