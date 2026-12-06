package ma.hdra.support;

import java.time.Duration;
import java.time.Instant;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/** {@code user:<sub>} is a valid token for an hour; anything else is a bad token. */
@TestConfiguration(proxyBeanMethods = false)
public class StubJwt {

    @Bean
    JwtDecoder jwtDecoder() {
        return token -> {
            var parts = token.split(":", 2);
            if (parts.length != 2 || !parts[0].equals("user")) {
                throw new BadJwtException("bad token");
            }
            var now = Instant.now();
            return Jwt.withTokenValue(token)
                    .header("alg", "none")
                    .subject(parts[1])
                    .issuedAt(now)
                    .expiresAt(now.plus(Duration.ofHours(1)))
                    .build();
        };
    }
}
