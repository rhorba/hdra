package ma.hdra.presence.adapter.web;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.List;
import ma.hdra.gateway.PresenceLookup;
import ma.hdra.messaging.ConversationMembers;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/** Review 2.3: with Redis down the endpoint answers 503, which the client shows as "presence unknown". */
class PresenceControllerTest {

    final ConversationMembers members = (conversationId, seq) -> List.of("amina", "youssef");

    @BeforeEach
    void signedInAsAmina() {
        var jwt = Jwt.withTokenValue("t")
                .header("alg", "none")
                .subject("amina")
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void redisDownIs503WithoutTheCause() throws Exception {
        PresenceLookup down = users -> {
            throw new RedisConnectionFailureException("redis://secret-host:6379 refused");
        };

        mvc(down)
                .perform(get("/api/v1/conversations/c1/presence"))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("Presence is unavailable right now."));
    }

    private org.springframework.test.web.servlet.MockMvc mvc(PresenceLookup presence) {
        return MockMvcBuilders.standaloneSetup(new PresenceController(members, presence))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .build();
    }
}
