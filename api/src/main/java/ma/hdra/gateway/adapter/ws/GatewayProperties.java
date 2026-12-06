package ma.hdra.gateway.adapter.ws;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * @param allowedOrigins browser origins allowed to open {@code /ws} ({@code APP_CORS_ORIGIN})
 * @param authDeadline time a new socket has to send its {@code auth} frame (security doc: 5 s)
 * @param idleTimeout a socket silent this long is closed; clients ping every 25 s, so this is two missed pings
 * @param sendBurst sends a user may make at once on this node before {@code RATE_LIMITED}
 * @param sendRefillEvery one send comes back per interval (200 ms = 5/s sustained)
 * @param routeTtl how long a device's {@code route:{userId}} entry lives without a ping (story 2.1: 60 s)
 */
@ConfigurationProperties("hdra.gateway")
record GatewayProperties(
        List<String> allowedOrigins,
        Duration authDeadline,
        Duration idleTimeout,
        int sendBurst,
        Duration sendRefillEvery,
        Duration routeTtl) {}
