package ma.hdra.gateway.adapter.ws;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * @param allowedOrigins browser origins allowed to open {@code /ws} ({@code APP_CORS_ORIGIN})
 * @param authDeadline time a new socket has to send its {@code auth} frame (security doc: 5 s)
 * @param idleTimeout a socket silent this long is closed; clients ping every 25 s, so this is two missed pings
 * @param routeTtl how long a device's {@code route:{userId}} entry lives without a ping (story 2.1: 60 s)
 * @param maxSocketsPerUser live devices one user may have across all nodes (story 4.3: 5); checked at startup
 * @param drainTimeout story 6.1: on shutdown, how long to wait for sockets closed with {@code 4503} to finish closing
 */
@ConfigurationProperties("hdra.gateway")
record GatewayProperties(
        List<String> allowedOrigins,
        Duration authDeadline,
        Duration idleTimeout,
        Duration routeTtl,
        @DefaultValue("5") int maxSocketsPerUser,
        @DefaultValue("10s") Duration drainTimeout) {

    GatewayProperties {
        if (maxSocketsPerUser < 1) {
            throw new IllegalArgumentException("max sockets per user must be 1 or more");
        }
    }
}
