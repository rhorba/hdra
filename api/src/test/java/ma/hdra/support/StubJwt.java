package ma.hdra.support;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * {@code user:<sub>} is a valid token for an hour; {@code admin:<sub>} is one that also carries Keycloak's
 * {@code realm_access.roles: ["platform-admin"]} (story 5.1); anything else is a bad token. In an
 * {@code Authorization: Bearer} header write {@code user.<sub>} / {@code admin.<sub>}: Spring rejects a bearer token
 * with a {@code ':'} before it is decoded.
 */
@TestConfiguration(proxyBeanMethods = false)
public class StubJwt {

    @Bean
    JwtDecoder jwtDecoder() {
        return token -> {
            var parts = token.split("[:.]", 2);
            if (parts.length != 2 || !(parts[0].equals("user") || parts[0].equals("admin"))) {
                throw new BadJwtException("bad token");
            }
            var now = Instant.now();
            var jwt = Jwt.withTokenValue(token)
                    .header("alg", "none")
                    .subject(parts[1])
                    .issuedAt(now)
                    .expiresAt(now.plus(Duration.ofHours(1)));
            if (parts[0].equals("admin")) {
                jwt.claim("realm_access", Map.of("roles", List.of("platform-admin")));
            }
            return jwt.build();
        };
    }
}
