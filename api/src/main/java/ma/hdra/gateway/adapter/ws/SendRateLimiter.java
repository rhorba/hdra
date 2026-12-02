package ma.hdra.gateway.adapter.ws;

import io.github.bucket4j.Bucket;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;

/**
 * One token bucket per user on this node (story 1.4, option 🟡). Per node, not global: a user spread over several
 * nodes gets each node's allowance until story 4.3 moves the buckets to Redis.
 *
 * <p>Buckets are not dropped when a socket closes, or reconnecting would buy a fresh burst. A periodic sweep removes
 * only buckets that have refilled to capacity: a full bucket behaves exactly like a new one, so dropping it changes
 * nothing for its user and idle users cost no memory.
 */
@Component
class SendRateLimiter implements DisposableBean {

    static final Duration SWEEP_EVERY = Duration.ofMinutes(1);

    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();
    private final int burst;
    private final Duration refillEvery;
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("send-bucket-sweep").factory());

    SendRateLimiter(GatewayProperties properties) {
        this.burst = properties.sendBurst();
        this.refillEvery = properties.sendRefillEvery();
        sweeper.scheduleWithFixedDelay(
                this::sweep, SWEEP_EVERY.toMillis(), SWEEP_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    boolean tryAcquire(String userId) {
        return buckets.computeIfAbsent(userId, id -> newBucket()).tryConsume(1);
    }

    /** Drops every bucket that is back to full capacity. */
    void sweep() {
        buckets.keySet()
                .forEach(userId -> buckets.computeIfPresent(
                        userId, (id, bucket) -> bucket.getAvailableTokens() >= burst ? null : bucket));
    }

    boolean isTracked(String userId) {
        return buckets.containsKey(userId);
    }

    @Override
    public void destroy() {
        sweeper.shutdownNow();
    }

    private Bucket newBucket() {
        return Bucket.builder()
                .addLimit(limit -> limit.capacity(burst).refillGreedy(1, refillEvery))
                .build();
    }
}
