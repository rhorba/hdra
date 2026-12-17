package ma.hdra.shared.flags;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Story 5.1: one {@link FeatureFlags} for every module, over the {@code featureFlags} collection. A change saved on any
 * pod is published on {@link RedisFlagChanges#CHANNEL}, and every pod listens there to drop its cached flags.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(FlagsProperties.class)
class FlagsConfig {

    @Bean
    FlagStore flagStore(MongoTemplate mongo) {
        return new MongoFlagStore(mongo);
    }

    @Bean
    FeatureFlags featureFlags(FlagStore store, FlagsProperties properties, MeterRegistry meters) {
        return new FeatureFlags(store, Clock.systemUTC(), properties.cacheTtl(), meters);
    }

    @Bean
    FlagAdmin flagAdmin(FlagStore store, FeatureFlags flags, StringRedisTemplate redis) {
        return new FlagAdmin(store, flags, Clock.systemUTC(), new RedisFlagChanges(redis));
    }

    /** Its own container: the gateway's is that module's internals, and flag changes are rare and cheap to handle. */
    @Bean
    RedisMessageListenerContainer flagChanges(RedisConnectionFactory connections, FeatureFlags flags) {
        var container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connections);
        // invalidate() is one atomic increment: run it on the Redis thread, never a new thread per message.
        container.setTaskExecutor(new SyncTaskExecutor());
        container.addMessageListener(new FlagChangeListener(flags), new ChannelTopic(RedisFlagChanges.CHANNEL));
        return container;
    }
}
