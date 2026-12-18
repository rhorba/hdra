package ma.hdra.ai.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/** Story 5.2, system design §failures "AI provider down or slow": a breaker and a time limit around the provider. */
@ExtendWith(OutputCaptureExtension.class)
class ProviderGuardTest {

    final java.util.concurrent.ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    @AfterEach
    void stop() {
        executor.shutdownNow();
    }

    @Test
    void anAnswerInTimePassesThrough() {
        var guard = guard(Duration.ofSeconds(2), 10, 5);

        assertThat(guard.call(() -> "ok")).isEqualTo("ok");
    }

    @Test
    void aProviderErrorIsUnavailable() {
        var guard = guard(Duration.ofSeconds(2), 10, 5);

        assertThatThrownBy(() -> guard.call(() -> {
                    throw new IllegalStateException("provider said no");
                }))
                .isInstanceOf(ProviderGuard.Unavailable.class)
                .hasMessageContaining("IllegalStateException");
    }

    @Test
    void aSlowProviderIsCutOffAtTheTimeoutAndInterrupted() throws Exception {
        var guard = guard(Duration.ofMillis(200), 10, 5);
        var interrupted = new CountDownLatch(1);

        long started = System.nanoTime();
        assertThatThrownBy(() -> guard.call(() -> {
                    try {
                        Thread.sleep(10_000);
                    } catch (InterruptedException e) {
                        interrupted.countDown();
                    }
                    return "late";
                }))
                .isInstanceOf(ProviderGuard.Unavailable.class)
                .hasMessageContaining("TimeoutException");

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(5));
        assertThat(interrupted.await(5, TimeUnit.SECONDS))
                .as("the provider call is cancelled")
                .isTrue();
    }

    @Test
    void afterEnoughFailuresTheBreakerOpensAndTheProviderIsNotCalled(CapturedOutput output) {
        var guard = guard(Duration.ofSeconds(2), 4, 4);
        var calls = new AtomicInteger();
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> guard.call(() -> {
                        calls.incrementAndGet();
                        throw new IllegalStateException("down");
                    }))
                    .isInstanceOf(ProviderGuard.Unavailable.class);
        }
        assertThat(guard.state()).isEqualTo(CircuitBreaker.State.OPEN);

        assertThatThrownBy(() -> guard.call(() -> {
                    calls.incrementAndGet();
                    return "ok";
                }))
                .isInstanceOf(ProviderGuard.Unavailable.class)
                .hasMessageContaining("open");
        assertThat(calls).hasValue(4);
        assertThat(output.getAll())
                .contains("AI summary circuit breaker: CLOSED -> OPEN (last failure: IllegalStateException)")
                .doesNotContain("IllegalStateException: down");
    }

    private ProviderGuard guard(Duration timeout, int window, int minimumCalls) {
        var properties = new AiProperties(
                "echo", 10, timeout, new AiProperties.Breaker(window, minimumCalls, 50, Duration.ofSeconds(30)));
        return new ProviderGuard(properties, executor);
    }
}
