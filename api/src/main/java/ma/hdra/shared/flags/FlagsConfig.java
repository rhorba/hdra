package ma.hdra.shared.flags;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Story 5.1: one {@link FeatureFlags} for every module, over the {@code featureFlags} collection. */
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
    FlagAdmin flagAdmin(FlagStore store, FeatureFlags flags) {
        return new FlagAdmin(store, flags, Clock.systemUTC());
    }
}
