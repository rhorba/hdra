package ma.hdra.shared.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** Stateless JWT resource server; Keycloak realm {@code hdra} issues the tokens (security doc). */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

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
                        // The handshake is anonymous; the gateway authenticates the first frame (security doc §2).
                        .requestMatchers("/ws")
                        .permitAll()
                        .anyRequest()
                        .authenticated())
                .oauth2ResourceServer(rs -> rs.jwt(Customizer.withDefaults()))
                .build();
    }
}
