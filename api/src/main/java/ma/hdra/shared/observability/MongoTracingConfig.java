package ma.hdra.shared.observability;

import com.mongodb.observability.ObservabilitySettings;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Story 6.3: the driver's own Micrometer observation (driver 5.8), so each command is a span inside the WebSocket
 * send's trace. Boot 4 does not wire it. Command payloads are never traced: they hold ciphertext and member ids.
 */
@Configuration(proxyBeanMethods = false)
class MongoTracingConfig {

    @Bean
    MongoClientSettingsBuilderCustomizer mongoTracing(ObservationRegistry observations) {
        var settings = ObservabilitySettings.micrometerBuilder()
                .observationRegistry(observations)
                .enableCommandPayloadTracing(false)
                .build();
        return builder -> builder.observabilitySettings(settings);
    }
}
