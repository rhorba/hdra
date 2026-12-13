package ma.hdra.shared.ratelimit;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Bound from {@code hdra.rate-limits.<scope>.*}; the prefix is {@code hdra} so each scope sits directly under
 * {@code rate-limits}. Every value is checked at startup: a limit of zero or less fails the context.
 *
 * @param rateLimits each named limit, e.g. {@code send}
 */
@ConfigurationProperties("hdra")
record RateLimitProperties(Map<String, Limit> rateLimits) {

    RateLimitProperties {
        rateLimits = rateLimits == null ? Map.of() : Map.copyOf(rateLimits);
    }

    /**
     * @param burst requests a user may make at once (the bucket's capacity)
     * @param perMinute sustained rate: this many tokens come back, evenly, over every minute
     * @param version bumped with any change to {@code burst} or {@code perMinute}: buckets already in Redis under a
     *     lower version take the new limit (tokens kept in proportion); a node still on a lower version does not revert
     *     it (Bucket4j implicit configuration replacement)
     */
    record Limit(
            long burst, long perMinute, @DefaultValue("1") long version) {

        Limit {
            if (burst <= 0 || perMinute <= 0) {
                throw new IllegalArgumentException("rate limit burst and per-minute must be positive");
            }
            if (version < 1) {
                throw new IllegalArgumentException("rate limit version must be 1 or more");
            }
        }
    }
}
