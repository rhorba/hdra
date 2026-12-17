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
    FeatureFlags featureFlags(MongoTemplate mongo, FlagsProperties properties, MeterRegistry meters) {
        return new FeatureFlags(new MongoFlagStore(mongo), Clock.systemUTC(), properties.cacheTtl(), meters);
    }
}
