package ma.hdra.ai.application;

import io.github.resilience4j.circuitbreaker.CallNotPermittedException;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Story 5.2, system design §failures "AI provider down or slow": every provider call runs on its own (virtual) thread
 * and the request waits at most {@code hdra.ai.timeout}; a call still running then is cancelled (interrupted) and the
 * request is freed. Errors and timeouts count as failures in a circuit breaker; once it opens, calls are refused at once
 * for {@code open-for} without reaching the provider. Chat never goes through here, so it is unaffected.
 */
public class ProviderGuard {

    /** The provider gave no usable answer; the message names the cause class only, never content. */
    public static final class Unavailable extends RuntimeException {

        Unavailable(String reason, Throwable cause) {
            super(reason, cause);
        }
    }

    private static final Logger log = LoggerFactory.getLogger(ProviderGuard.class);

    private final CircuitBreaker breaker;
    private final ExecutorService executor;
    private final long timeoutMillis;

    public ProviderGuard(AiProperties properties, ExecutorService executor) {
        var b = properties.breaker();
        this.breaker = CircuitBreaker.of(
                "ai-summary",
                CircuitBreakerConfig.custom()
                        .slidingWindowType(CircuitBreakerConfig.SlidingWindowType.COUNT_BASED)
                        .slidingWindowSize(b.slidingWindow())
                        .minimumNumberOfCalls(b.minimumCalls())
                        .failureRateThreshold(b.failureRate())
                        .waitDurationInOpenState(b.openFor())
                        .build());
        // State changes at WARN with the cause class of the last failure; never a message (it may echo content).
        var lastFailure = new AtomicReference<String>("none");
        breaker.getEventPublisher()
                .onError(e -> lastFailure.set(e.getThrowable().getClass().getSimpleName()))
                .onStateTransition(e -> log.warn(
                        "AI summary circuit breaker: {} -> {} (last failure: {})",
                        e.getStateTransition().getFromState(),
                        e.getStateTransition().getToState(),
                        lastFailure.get()));
        this.executor = executor;
        this.timeoutMillis = properties.timeout().toMillis();
    }

    /** @throws Unavailable when the breaker is open, the call fails, or it takes longer than the timeout */
    public <T> T call(Supplier<T> call) {
        try {
            return breaker.executeCallable(() -> inTime(call));
        } catch (CallNotPermittedException e) {
            throw new Unavailable("circuit breaker open", e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new Unavailable("interrupted", e);
        } catch (Exception e) {
            throw new Unavailable(e.getClass().getSimpleName(), e);
        }
    }

    CircuitBreaker.State state() {
        return breaker.getState();
    }

    private <T> T inTime(Supplier<T> call) throws Exception {
        Future<T> future = executor.submit(call::get);
        try {
            return future.get(timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException | InterruptedException e) {
            future.cancel(true);
            throw e;
        } catch (ExecutionException e) {
            throw e.getCause() instanceof Exception cause ? cause : e;
        }
    }
}
