package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Map;
import java.util.TreeMap;
import ma.hdra.TestcontainersConfiguration;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Story 4.3: REST routes are limited per user and per class, globally in Redis. Search is set to 2 at once and 1 a
 * minute here, so the third search within the test is over the limit.
 */
@SpringBootTest(
        properties = {
            "hdra.rate-limits.search.burst=2",
            "hdra.rate-limits.search.per-minute=1",
            "hdra.rate-limits.read.burst=5",
            "hdra.rate-limits.read.per-minute=60"
        })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class RestRateLimitIT {

    static final String SEARCH = "/api/v1/users?q=zz";

    @Autowired
    MockMvc mvc;

    @Autowired
    LettuceRemoteBuckets remote;

    @Autowired
    RequestMappingHandlerMapping requestMappingHandlerMapping;

    /** Counts must be global (Redis), not per node, for exact numbers: wait for the limiter's connection. */
    @BeforeEach
    void redisConnected() {
        RateLimiterRedisIT.awaitConnected(remote);
    }

    ResultActions as(String userId, String url) throws Exception {
        return mvc.perform(get(url).with(jwt().jwt(j -> j.subject(userId))));
    }

    @Test
    void overTheSearchLimitIs429WithRetryAfterAndAProblemWhileOthersAreUnaffected(CapturedOutput output)
            throws Exception {
        as("rl-amina", SEARCH)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users").isArray());
        as("rl-amina", SEARCH)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users").isArray());

        var denied = as("rl-amina", SEARCH)
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentType("application/problem+json"))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Too Many Requests"))
                .andExpect(jsonPath("$.status").value(429))
                .andExpect(jsonPath("$.instance").value("/api/v1/users"))
                .andExpect(header().exists("Retry-After"))
                .andReturn()
                .getResponse();
        assertThat(Long.parseLong(denied.getHeader("Retry-After"))).isGreaterThanOrEqualTo(1);
        assertThat(denied.getContentAsString()).doesNotContain("rl-amina");

        as("rl-youssef", SEARCH).andExpect(status().isOk());
        as("rl-amina", "/api/v1/conversations").andExpect(status().isOk());
        assertThat(output.getAll()).as("no user id logged").doesNotContain("rl-amina");
    }

    @Test
    void readRoutesShareOneAllowancePerUser() throws Exception {
        for (int i = 0; i < 5; i++) {
            as("rl-salma", "/api/v1/conversations").andExpect(status().isOk());
        }

        as("rl-salma", "/api/v1/conversations/any/presence").andExpect(status().isTooManyRequests());
        as("rl-salma", SEARCH).andExpect(status().isOk());
    }

    @Test
    void withoutATokenSecurityAnswersFirst() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get(SEARCH)).andExpect(status().isUnauthorized());
        }
    }

    @Test
    void everyApiRouteNamesARateLimitClass() {
        assertThat(requestMappingHandlerMapping.getHandlerMethods().keySet())
                .as("the API's routes are mapped")
                .anyMatch(info -> info.getPatternValues().contains("/api/v1/users"));
        assertThat(RateLimitedRoutes.unclassified(requestMappingHandlerMapping))
                .as("every /api/** handler needs @RateLimited")
                .isEmpty();
    }

    /** Each route is in the class the story gives it, so a swapped class (say presign marked read) fails here. */
    @Test
    void eachRouteIsInItsClass() {
        var scopes = new TreeMap<String, String>();
        requestMappingHandlerMapping.getHandlerMethods().forEach((info, handler) -> {
            var scope = RateLimitInterceptor.scopeOf(handler);
            if (scope != null) {
                scopes.put(
                        handler.getBeanType().getSimpleName() + "#"
                                + handler.getMethod().getName(),
                        scope);
            }
        });
        assertThat(scopes)
                .containsExactlyInAnyOrderEntriesOf(Map.ofEntries(
                        Map.entry("UsersController#search", "search"),
                        Map.entry("MediaController#presign", "presign"),
                        Map.entry("MediaController#view", "read"),
                        Map.entry("ConversationController#create", "write"),
                        Map.entry("ConversationController#changeMembers", "write"),
                        Map.entry("ConversationController#changeRole", "write"),
                        Map.entry("ConversationController#changeSettings", "write"),
                        Map.entry("ConversationController#messages", "read"),
                        Map.entry("ConversationController#deleteMessage", "write"),
                        Map.entry("ConversationController#list", "read"),
                        Map.entry("SyncController#sync", "read"),
                        Map.entry("PresenceController#presence", "read"),
                        Map.entry("SummaryController#summarise", "write"),
                        Map.entry("FlagsController#enabledForMe", "read"),
                        Map.entry("FlagsController#all", "read"),
                        Map.entry("FlagsController#put", "write")));
    }
}
