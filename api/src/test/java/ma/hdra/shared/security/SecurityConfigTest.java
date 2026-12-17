package ma.hdra.shared.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.function.UnaryOperator;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

/** Story 5.1: Keycloak realm roles become {@code ROLE_<role>} authorities; scopes keep their {@code SCOPE_} ones. */
class SecurityConfigTest {

    static Jwt token(UnaryOperator<Jwt.Builder> claims) {
        var now = Instant.now();
        return claims.apply(Jwt.withTokenValue("t")
                        .header("alg", "none")
                        .subject("amina")
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(300)))
                .build();
    }

    static List<String> allAuthorities(Jwt jwt) {
        return SecurityConfig.jwtAuthenticationConverter().convert(jwt).getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .toList();
    }

    /** Roles and scopes; Spring Security's own {@code FACTOR_*} authorities are checked apart. */
    static List<String> authorities(Jwt jwt) {
        return allAuthorities(jwt).stream()
                .filter(a -> !a.startsWith("FACTOR_"))
                .toList();
    }

    @Test
    void realmRolesBecomeRoleAuthorities() {
        var jwt = token(b -> b.claim("realm_access", Map.of("roles", List.of("platform-admin", "default-roles-hdra"))));

        assertThat(authorities(jwt)).containsExactlyInAnyOrder("ROLE_platform-admin", "ROLE_default-roles-hdra");
    }

    @Test
    void scopesStillBecomeScopeAuthorities() {
        var jwt = token(b ->
                b.claim("scope", "openid profile").claim("realm_access", Map.of("roles", List.of("platform-admin"))));

        assertThat(authorities(jwt)).containsExactlyInAnyOrder("SCOPE_openid", "SCOPE_profile", "ROLE_platform-admin");
    }

    @Test
    void theSubjectIsStillThePrincipalName() {
        assertThat(SecurityConfig.jwtAuthenticationConverter()
                        .convert(token(b -> b))
                        .getName())
                .isEqualTo("amina");
    }

    @Test
    void springSecuritysBearerFactorIsKept() {
        var jwt = token(b -> b.claim("realm_access", Map.of("roles", List.of("platform-admin"))));

        assertThat(allAuthorities(jwt)).contains("FACTOR_BEARER");
    }

    @Test
    void noRealmAccessClaimMeansNoRoles() {
        assertThat(authorities(token(b -> b))).isEmpty();
    }

    @Test
    void aMalformedRealmAccessClaimMeansNoRoles() {
        assertThat(authorities(token(b -> b.claim("realm_access", "platform-admin"))))
                .isEmpty();
        assertThat(authorities(token(b -> b.claim("realm_access", Map.of("roles", "platform-admin")))))
                .isEmpty();
        assertThat(authorities(token(b -> b.claim("realm_access", Map.of("other", List.of("platform-admin"))))))
                .isEmpty();
    }

    @Test
    void entriesThatAreNotNonBlankStringsAreSkipped() {
        var jwt = token(b -> b.claim("realm_access", Map.of("roles", List.of(42, " ", "platform-admin", Map.of()))));

        assertThat(authorities(jwt)).containsExactly("ROLE_platform-admin");
    }
}
