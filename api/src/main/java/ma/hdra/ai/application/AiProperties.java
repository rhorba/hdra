package ma.hdra.ai.application;

import java.time.Duration;
import java.util.Locale;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Story 5.2, bound from {@code hdra.ai.*}.
 *
 * @param provider {@code AI_PROVIDER}: {@code ollama}, {@code anthropic} or {@code openai} (Spring AI builds that chat
 *     model), or {@code echo}, an offline stand-in for tests and demos that calls no model
 * @param dailyLimit summaries one user may ask for per UTC day
 * @param timeout how long one provider call may take before the caller gets 503
 * @param breaker the circuit breaker around the provider
 */
@ConfigurationProperties("hdra.ai")
public record AiProperties(
        @DefaultValue("ollama") String provider,
        @DefaultValue("10") int dailyLimit,
        @DefaultValue("20s") Duration timeout,
        @DefaultValue Breaker breaker) {

    public static final String ECHO = "echo";

    public AiProperties {
        provider = provider == null ? "" : provider.trim().toLowerCase(Locale.ROOT);
        if (dailyLimit < 1) {
            throw new IllegalArgumentException("hdra.ai.daily-limit must be at least 1");
        }
        if (timeout == null || !timeout.isPositive()) {
            throw new IllegalArgumentException("hdra.ai.timeout must be positive");
        }
    }

    public boolean echo() {
        return ECHO.equals(provider);
    }

    /**
     * @param slidingWindow the last calls the failure rate is measured over
     * @param minimumCalls calls needed before the rate counts
     * @param failureRate percent of failed (or timed-out) calls that opens the breaker
     * @param openFor how long an open breaker refuses calls before trying again; also the 503's {@code Retry-After}
     */
    public record Breaker(
            @DefaultValue("10") int slidingWindow,
            @DefaultValue("5") int minimumCalls,
            @DefaultValue("50") float failureRate,
            @DefaultValue("30s") Duration openFor) {

        public Breaker {
            if (slidingWindow < 1 || minimumCalls < 1) {
                throw new IllegalArgumentException(
                        "hdra.ai.breaker sliding-window and minimum-calls must be at least 1");
            }
            if (failureRate <= 0 || failureRate > 100) {
                throw new IllegalArgumentException("hdra.ai.breaker.failure-rate must be in (0, 100]");
            }
            if (openFor == null || !openFor.isPositive()) {
                throw new IllegalArgumentException("hdra.ai.breaker.open-for must be positive");
            }
        }
    }
}
