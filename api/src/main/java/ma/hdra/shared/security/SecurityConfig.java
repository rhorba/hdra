package ma.hdra.shared.security;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/** Stateless JWT resource server; Keycloak realm {@code hdra} issues the tokens (security doc). */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    /**
     * Story 5.1: the Keycloak realm role that may manage feature flags under {@code /api/v1/admin/**}. Defined, and
     * given to the seed user {@code admin@hdra.local}, in {@code deploy/keycloak/realm-hdra.json}; rename both together.
     */
    static final String PLATFORM_ADMIN = "platform-admin";

    /**
     * CSRF is off on purpose (java:S4502 reviewed): the API is stateless, authenticates only via the
     * {@code Authorization: Bearer} header (REST) or the first auth frame (WebSocket) and sets no auth cookies.
     */
    @Bean
    @SuppressWarnings("java:S4502")
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http.csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth.requestMatchers("/actuator/health/**", "/actuator/info")
                        .permitAll()
                        // Story 6.3: Prometheus scrapes without a token. The Ingress never routes /actuator, and the
                        // chart's NetworkPolicy admits only the ingress controller and the monitoring namespace.
                        .requestMatchers(HttpMethod.GET, "/actuator/prometheus")
                        .permitAll()
                        // The handshake is anonymous; the gateway authenticates the first frame (security doc §2).
                        .requestMatchers("/ws")
                        .permitAll()
                        .requestMatchers("/api/v1/admin/**")
                        .hasRole(PLATFORM_ADMIN)
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtAuthenticationConverter())))
                .build();
    }

    /**
     * Spring's default ({@code scope} → {@code SCOPE_*}, subject as the name) plus Keycloak's realm roles: each string
     * in {@code realm_access.roles} becomes {@code ROLE_<role>}.
     */
    static JwtAuthenticationConverter jwtAuthenticationConverter() {
        var scopes = new JwtGrantedAuthoritiesConverter();
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            var authorities = new ArrayList<GrantedAuthority>(scopes.convert(jwt));
            authorities.addAll(realmRoles(jwt));
            return authorities;
        });
        return converter;
    }

    /** A missing or malformed claim grants no role; entries that are not non-blank strings are skipped. */
    static List<GrantedAuthority> realmRoles(Jwt jwt) {
        if (!(jwt.getClaims().get("realm_access") instanceof Map<?, ?> access)
                || !(access.get("roles") instanceof Collection<?> roles)) {
            return List.of();
        }
        return roles.stream()
                .filter(String.class::isInstance)
                .map(String.class::cast)
                .filter(role -> !role.isBlank())
                .<GrantedAuthority>map(role -> new SimpleGrantedAuthority("ROLE_" + role))
                .toList();
    }
}
