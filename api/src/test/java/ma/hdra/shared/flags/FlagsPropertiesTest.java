package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Story 5.1: the snapshot TTL binds from {@code hdra.flags.cache-ttl}, 30 s when unset, and zero or less fails. */
class FlagsPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(FlagsProperties.class)
    static class Bound {}

    final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Bound.class);

    @Test
    void defaultsToThirtySeconds() {
        runner.run(context ->
                assertThat(context.getBean(FlagsProperties.class).cacheTtl()).isEqualTo(Duration.ofSeconds(30)));
    }

    @Test
    void bindsTheConfiguredTtl() {
        runner.withPropertyValues("hdra.flags.cache-ttl=5s")
                .run(context -> assertThat(
                                context.getBean(FlagsProperties.class).cacheTtl())
                        .isEqualTo(Duration.ofSeconds(5)));
    }

    @Test
    void aZeroTtlFailsStartup() {
        runner.withPropertyValues("hdra.flags.cache-ttl=0s")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void aNegativeTtlFailsStartup() {
        runner.withPropertyValues("hdra.flags.cache-ttl=-1s")
                .run(context -> assertThat(context).hasFailed());
    }
}
