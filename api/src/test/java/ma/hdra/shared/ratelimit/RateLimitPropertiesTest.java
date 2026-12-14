package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

/** Story 4.3: limits bind from {@code hdra.rate-limits.<scope>.*} and a non-positive one stops startup. */
class RateLimitPropertiesTest {

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(RateLimitProperties.class)
    static class Bound {}

    final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Bound.class);

    @Test
    void bindsEachScopeByName() {
        runner.withPropertyValues("hdra.rate-limits.send.burst=20", "hdra.rate-limits.send.per-minute=120")
                .run(context -> assertThat(
                                context.getBean(RateLimitProperties.class).rateLimits())
                        .containsEntry("send", new RateLimitProperties.Limit(20, 120, 1)));
    }

    @Test
    void bindsAnExplicitVersion() {
        runner.withPropertyValues(
                        "hdra.rate-limits.send.burst=20",
                        "hdra.rate-limits.send.per-minute=120",
                        "hdra.rate-limits.send.version=2")
                .run(context -> assertThat(
                                context.getBean(RateLimitProperties.class).rateLimits())
                        .containsEntry("send", new RateLimitProperties.Limit(20, 120, 2)));
    }

    @Test
    void aVersionBelowOneFailsStartup() {
        runner.withPropertyValues(
                        "hdra.rate-limits.send.burst=20",
                        "hdra.rate-limits.send.per-minute=120",
                        "hdra.rate-limits.send.version=0")
                .run(context -> assertThat(context).hasFailed());
    }

    @Test
    void aNonPositiveLimitFailsStartup() {
        runner.withPropertyValues("hdra.rate-limits.send.burst=0", "hdra.rate-limits.send.per-minute=120")
                .run(context -> assertThat(context).hasFailed());
    }
}
