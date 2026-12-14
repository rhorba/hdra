package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.WebApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.EnableWebMvc;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Story 4.3: a scope with no configured limit fails startup; a route without a class fails the completeness check. */
class RateLimitWebConfigTest {

    @Configuration(proxyBeanMethods = false)
    @EnableWebMvc
    static class Mvc {}

    @RestController
    static class KnownScope {
        @RateLimited("search")
        @GetMapping("/api/v1/known")
        String known() {
            return "ok";
        }
    }

    @RestController
    static class UnknownScope {
        @RateLimited("serach")
        @GetMapping("/api/v1/typo")
        String typo() {
            return "ok";
        }
    }

    @RestController
    static class NoScope {
        @GetMapping("/api/v1/forgotten")
        String forgotten() {
            return "ok";
        }

        @GetMapping("/elsewhere")
        String elsewhere() {
            return "ok";
        }
    }

    final WebApplicationContextRunner runner = new WebApplicationContextRunner()
            .withUserConfiguration(Mvc.class, RateLimitWebConfig.class)
            .withBean(
                    RateLimiter.class,
                    () -> new RateLimiter(
                            new RateLimitProperties(Map.of("search", new RateLimitProperties.Limit(10, 60, 1))),
                            new RateLimiterTest.FakeRedis(),
                            new SimpleMeterRegistry()));

    @Test
    void configuredScopesStart() {
        runner.withUserConfiguration(KnownScope.class)
                .run(context -> assertThat(context).hasNotFailed());
    }

    @Test
    void anUnknownScopeFailsStartupNamingTheHandlerAndScope() {
        runner.withUserConfiguration(KnownScope.class, UnknownScope.class).run(context -> {
            assertThat(context).hasFailed();
            assertThat(NestedExceptionUtils.getMostSpecificCause(context.getStartupFailure()))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("serach")
                    .hasMessageContaining("typo")
                    .hasMessageNotContaining("#known");
        });
    }

    @Test
    void theCompletenessCheckFlagsAnApiRouteWithoutAClass() {
        runner.withUserConfiguration(KnownScope.class, NoScope.class).run(context -> {
            var mapping = context.getBean("requestMappingHandlerMapping", RequestMappingHandlerMapping.class);
            assertThat(RateLimitedRoutes.unclassified(mapping)).containsExactly("NoScope#forgotten");
        });
    }
}
