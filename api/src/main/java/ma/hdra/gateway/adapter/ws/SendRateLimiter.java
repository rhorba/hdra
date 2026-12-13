package ma.hdra.gateway.adapter.ws;

import ma.hdra.shared.ratelimit.RateLimiter;
import org.springframework.stereotype.Component;

/**
 * The {@code send} limit (story 1.4, global since story 4.3): one bucket per user in Redis, shared by every node, so
 * neither reconnecting nor spreading devices over nodes buys a fresh burst. Numbers are
 * {@code hdra.rate-limits.send.*} (security doc: burst 20, 120 a minute); while Redis is down each node limits on its
 * own.
 */
@Component
class SendRateLimiter {

    static final String SCOPE = "send";

    private final RateLimiter limiter;

    SendRateLimiter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    boolean tryAcquire(String userId) {
        return limiter.tryAcquire(SCOPE, userId).allowed();
    }
}
