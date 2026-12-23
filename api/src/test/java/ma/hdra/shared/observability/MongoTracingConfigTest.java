package ma.hdra.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.MongoClientSettings;
import com.mongodb.observability.micrometer.MicrometerObservabilitySettings;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;

/** Story 6.3: one span per Mongo command, and never the command's documents (message bodies are ciphertext). */
class MongoTracingConfigTest {

    @Test
    void observesEveryCommandWithoutItsPayload() {
        var registry = ObservationRegistry.create();
        var builder = MongoClientSettings.builder();

        new MongoTracingConfig().mongoTracing(registry).customize(builder);

        assertThat(builder.build().getObservabilitySettings())
                .isInstanceOfSatisfying(MicrometerObservabilitySettings.class, settings -> {
                    assertThat(settings.getObservationRegistry()).isSameAs(registry);
                    assertThat(settings.isEnableCommandPayloadTracing()).isFalse();
                });
    }
}
