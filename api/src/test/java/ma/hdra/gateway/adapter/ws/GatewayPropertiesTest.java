package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Story 4.3: the per-user device cap defaults to 5 and a cap below 1 stops startup. */
class GatewayPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(GatewayProperties.class)
    static class Bound {}

    final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Bound.class);

    @ParameterizedTest
    @ValueSource(ints = {0, -1})
    void aCapBelowOneIsRejected(int max) {
        assertThatThrownBy(() -> properties(max))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("max sockets per user");
    }

    @Test
    void aCapOfOneIsAccepted() {
        assertThat(properties(1).maxSocketsPerUser()).isEqualTo(1);
    }

    @Test
    void theCapDefaultsToFiveAndBindsFromConfiguration() {
        runner.run(
                context -> assertThat(context.getBean(GatewayProperties.class).maxSocketsPerUser())
                        .isEqualTo(5));
        runner.withPropertyValues("hdra.gateway.max-sockets-per-user=3")
                .run(context -> assertThat(
                                context.getBean(GatewayProperties.class).maxSocketsPerUser())
                        .isEqualTo(3));
        runner.withPropertyValues("hdra.gateway.max-sockets-per-user=0")
                .run(context -> assertThat(context).hasFailed());
    }

    private static GatewayProperties properties(int maxSocketsPerUser) {
        return new GatewayProperties(
                List.of(),
                Duration.ofSeconds(5),
                Duration.ofSeconds(60),
                Duration.ofSeconds(60),
                maxSocketsPerUser,
                Duration.ofSeconds(10));
    }
}
