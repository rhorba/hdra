package ma.hdra.shared.ratelimit;

import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;

/**
 * Per-user rate limits by name ("scope", e.g. {@code send}), story 4.3. Each scope and user has one token bucket in
 * Redis at {@code hdra:rl:{scope}:{userId}}, so a user spread over several nodes shares one allowance: {@code burst}
 * requests at once, then {@code perMinute} spread evenly over each minute. A key expires once its bucket would be full
 * again, so idle users cost Redis nothing.
 *
 * <p>Fail-open: when Redis fails or times out, the request is judged by a bucket on this node instead (same limit), a
 * WARN is logged at most once a minute and {@code hdra.ratelimit.fallback} counts it. Users are then limited per node,
 * not globally, until Redis answers again, which is logged once at INFO. After {@link #TRIP_AFTER} failures in a row
 * Redis is not asked at all for {@link #OPEN_FOR}, so a hung Redis costs each request nothing; then one call tries
 * again.
 *
 * <p>Local buckets are swept like story 1.4's: only those back to full capacity are dropped, since a full bucket behaves
 * exactly like a new one.
 *
 * <p>Story 6.3: {@code ratelimit.rejections} counts denied requests by scope only, whoever judged them.
 */
public class RateLimiter implements DisposableBean {

    /** Allowed, or denied with how long until one more request would be. */
    public record Decision(boolean allowed, Duration retryAfter) {

        static final Decision ALLOWED = new Decision(true, Duration.ZERO);

        /** {@code retryAfter} in whole seconds, rounded up and at least 1 when denied (for {@code Retry-After}). */
        public long retryAfterSeconds() {
            if (allowed) {
                return 0;
            }
            return Math.max(1, (retryAfter.toMillis() + 999) / 1000);
        }
    }

    static final Duration SWEEP_EVERY = Duration.ofMinutes(1);
    static final Duration WARN_EVERY = Duration.ofMinutes(1);
    static final int TRIP_AFTER = 3;
    static final Duration OPEN_FOR = Duration.ofSeconds(5);
    static final String KEY_PREFIX = "hdra:rl:";

    private static final Logger log = LoggerFactory.getLogger(RateLimiter.class);

    private final Map<String, Scope> scopes;
    private final RemoteBuckets remote;
    private final Map<String, LocalBucket> local = new ConcurrentHashMap<>();
    private final Counter fallbacks;
    /** By scope, all registered at startup so each series exists at 0. */
    private final Map<String, Counter> rejections;

    private final LongSupplier nanoTime;
    private final AtomicLong nextWarnAt;
    private final AtomicInteger failuresInARow = new AtomicInteger();
    private final AtomicLong skipRemoteUntil;
    private final AtomicBoolean fellBack = new AtomicBoolean();
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("rate-limit-sweep").factory());

    RateLimiter(RateLimitProperties properties, RemoteBuckets remote, MeterRegistry meters) {
        this(properties, remote, meters, System::nanoTime);
    }

    RateLimiter(RateLimitProperties properties, RemoteBuckets remote, MeterRegistry meters, LongSupplier nanoTime) {
        this.scopes = properties.rateLimits().entrySet().stream()
                .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, entry -> Scope.of(entry.getValue())));
        this.remote = remote;
        this.fallbacks = Counter.builder("hdra.ratelimit.fallback")
                .description("Rate-limit checks judged on this node because Redis failed")
                .register(meters);
        this.rejections = scopes.keySet().stream()
                .collect(Collectors.toUnmodifiableMap(
                        scope -> scope,
                        scope -> Counter.builder("ratelimit.rejections")
                                .description("Requests denied by a rate limit, by Redis or by this node's fallback")
                                .tag("scope", scope)
                                .register(meters)));
        this.nanoTime = nanoTime;
        long now = nanoTime.getAsLong();
        this.nextWarnAt = new AtomicLong(now);
        this.skipRemoteUntil = new AtomicLong(now);
        sweeper.scheduleWithFixedDelay(
                this::sweep, SWEEP_EVERY.toMillis(), SWEEP_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    /**
     * Takes one request from {@code userId}'s {@code scope} allowance.
     *
     * @throws IllegalArgumentException if no {@code hdra.rate-limits.<scope>} is configured (a programming error)
     */
    public Decision tryAcquire(String scope, String userId) {
        var limit = scopes.get(scope);
        if (limit == null) {
            throw new IllegalArgumentException("unknown rate-limit scope: " + scope);
        }
        var key = KEY_PREFIX + scope + ":" + userId;
        var probe = remoteIsSkipped() ? null : tryRemote(scope, key, limit);
        if (probe == null) {
            fallbacks.increment();
            probe = local.computeIfAbsent(key, k -> limit.newLocalBucket())
                    .bucket()
                    .tryConsumeAndReturnRemaining(1);
        }
        if (probe.isConsumed()) {
            return Decision.ALLOWED;
        }
        rejections.get(scope).increment();
        return new Decision(false, Duration.ofNanos(Math.max(1, probe.getNanosToWaitForRefill())));
    }

    /** Whether {@code hdra.rate-limits.<scope>} is configured. */
    boolean hasScope(String scope) {
        return scopes.containsKey(scope);
    }

    /** How many checks were judged on this node because Redis failed or was being skipped. */
    public long fallbacks() {
        return (long) fallbacks.count();
    }

    /** Drops every local bucket that is back to full capacity. */
    void sweep() {
        local.keySet().forEach(key -> local.computeIfPresent(key, (k, b) -> b.isFull() ? null : b));
    }

    boolean isTrackedLocally(String scope, String userId) {
        return local.containsKey(KEY_PREFIX + scope + ":" + userId);
    }

    @Override
    public void destroy() {
        sweeper.shutdownNow();
    }

    private boolean remoteIsSkipped() {
        return failuresInARow.get() >= TRIP_AFTER && nanoTime.getAsLong() - skipRemoteUntil.get() < 0;
    }

    /** The remote verdict, or {@code null} when Redis failed. */
    private ConsumptionProbe tryRemote(String scope, String key, Scope limit) {
        try {
            var probe = remote.tryConsume(key, limit.configuration(), limit.version());
            failuresInARow.set(0);
            if (fellBack.compareAndSet(true, false)) {
                log.info("Redis rate limits answer again; checks are global across nodes once more");
            }
            return probe;
        } catch (RuntimeException e) {
            fellBack.set(true);
            if (failuresInARow.incrementAndGet() >= TRIP_AFTER) {
                skipRemoteUntil.set(nanoTime.getAsLong() + OPEN_FOR.toNanos());
            }
            warn(scope, e);
            return null;
        }
    }

    private void warn(String scope, RuntimeException e) {
        long now = nanoTime.getAsLong();
        long due = nextWarnAt.get();
        if (now - due >= 0 && nextWarnAt.compareAndSet(due, now + WARN_EVERY.toNanos())) {
            // No user id, no key: the scope and the failure (Redis host and cause) are enough to act on.
            log.warn(
                    "Redis rate limits unavailable ({}: {}), scope {} falls back to per-node buckets",
                    e.getClass().getSimpleName(),
                    e.getMessage(),
                    scope);
        }
    }

    private record Scope(BucketConfiguration configuration, long capacity, long version) {

        static Scope of(RateLimitProperties.Limit limit) {
            var bandwidth = Bandwidth.builder()
                    .capacity(limit.burst())
                    .refillGreedy(limit.perMinute(), Duration.ofMinutes(1))
                    .build();
            return new Scope(BucketConfiguration.builder().addLimit(bandwidth).build(), limit.burst(), limit.version());
        }

        LocalBucket newLocalBucket() {
            return new LocalBucket(
                    Bucket.builder().addLimit(configuration.getBandwidths()[0]).build(), capacity);
        }
    }

    private record LocalBucket(Bucket bucket, long capacity) {

        boolean isFull() {
            return bucket.getAvailableTokens() >= capacity;
        }
    }
}
