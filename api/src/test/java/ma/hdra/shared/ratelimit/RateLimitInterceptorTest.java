package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import tools.jackson.databind.json.JsonMapper;

/** Story 4.3: the REST limit takes the caller from the token and answers 429 with Retry-After once spent. */
class RateLimitInterceptorTest {

    static final RateLimitProperties PROPERTIES =
            new RateLimitProperties(Map.of("search", new RateLimitProperties.Limit(1, 1, 1)));

    static class Routes {
        @RateLimited("search")
        void search() {}

        void unclassified() {}
    }

    @RateLimited("search")
    static class ClassifiedRoutes {
        void any() {}
    }

    final RateLimiterTest.FakeRedis redis = new RateLimiterTest.FakeRedis();
    final RateLimiter limiter = new RateLimiter(PROPERTIES, redis, new SimpleMeterRegistry());
    final RateLimitInterceptor interceptor = new RateLimitInterceptor(limiter);
    final MockHttpServletResponse response = new MockHttpServletResponse();

    @AfterEach
    void stop() {
        limiter.destroy();
        SecurityContextHolder.clearContext();
    }

    static HandlerMethod handler(Object bean, String name) throws NoSuchMethodException {
        return new HandlerMethod(bean, bean.getClass().getDeclaredMethod(name));
    }

    static MockHttpServletRequest request() {
        return new MockHttpServletRequest("GET", "/api/v1/users");
    }

    static void signIn(String subject) {
        var jwt = Jwt.withTokenValue("token-of-" + subject)
                .header("alg", "none")
                .subject(subject)
                .issuedAt(Instant.now())
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @Test
    void anAllowedRequestPassesUntouched() throws Exception {
        signIn("u-1");

        assertThat(interceptor.preHandle(request(), response, handler(new Routes(), "search")))
                .isTrue();
        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getHeader("Retry-After")).isNull();
        assertThat(redis.buckets).containsOnlyKeys("hdra:rl:search:u-1");
    }

    @Test
    void aSpentAllowanceIs429WithRetryAfterAndAProblemWithoutTheUserOrToken() throws Exception {
        signIn("u-1");
        var search = handler(new Routes(), "search");
        interceptor.preHandle(request(), new MockHttpServletResponse(), search);

        assertThat(interceptor.preHandle(request(), response, search)).isFalse();

        assertThat(response.getStatus()).isEqualTo(429);
        assertThat(Long.parseLong(response.getHeader("Retry-After"))).isGreaterThanOrEqualTo(1);
        assertThat(response.getContentType()).isEqualTo("application/problem+json");
        var body = response.getContentAsString();
        var problem = JsonMapper.builder().build().readTree(body);
        assertThat(problem.get("title").asString()).isEqualTo("Too Many Requests");
        assertThat(problem.get("status").asInt()).isEqualTo(429);
        assertThat(problem.get("instance").asString()).isEqualTo("/api/v1/users");
        assertThat(problem.get("detail").asString()).isNotBlank();
        assertThat(body).doesNotContain("u-1", "token-of-", "search");
    }

    @Test
    void aTypeLevelScopeCoversItsHandlers() throws Exception {
        signIn("u-2");
        var any = handler(new ClassifiedRoutes(), "any");

        assertThat(interceptor.preHandle(request(), response, any)).isTrue();
        assertThat(interceptor.preHandle(request(), response, any)).isFalse();
    }

    @Test
    void aHandlerWithoutAScopeIsNotLimited() throws Exception {
        signIn("u-3");
        var unclassified = handler(new Routes(), "unclassified");

        for (int i = 0; i < 3; i++) {
            assertThat(interceptor.preHandle(request(), response, unclassified)).isTrue();
        }
        assertThat(redis.calls).isZero();
    }

    @Test
    void withoutAJwtCallerTheRequestPasses() throws Exception {
        var search = handler(new Routes(), "search");

        assertThat(interceptor.preHandle(request(), response, search)).isTrue();
        SecurityContextHolder.getContext()
                .setAuthentication(new AnonymousAuthenticationToken(
                        "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertThat(interceptor.preHandle(request(), response, search)).isTrue();
        assertThat(interceptor.preHandle(request(), response, search)).isTrue();
        assertThat(redis.calls).isZero();
    }

    @Test
    void aNonMethodHandlerPasses() throws Exception {
        signIn("u-4");

        assertThat(interceptor.preHandle(request(), response, new Object())).isTrue();
        assertThat(redis.calls).isZero();
    }
}
