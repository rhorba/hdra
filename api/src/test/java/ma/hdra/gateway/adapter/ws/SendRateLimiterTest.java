package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Story 1.4: per-user bucket on this node. */
class SendRateLimiterTest {

    final SendRateLimiter limiter = limiter(Duration.ofMinutes(1));

    static SendRateLimiter limiter(Duration refillEvery) {
        return new SendRateLimiter(new GatewayProperties(
                List.of(), Duration.ofSeconds(5), Duration.ofSeconds(60), 3, refillEvery, Duration.ofSeconds(60)));
    }

    @AfterEach
    void stop() {
        limiter.destroy();
    }

    @Test
    void allowsTheBurstThenRefuses() {
        var allowed =
                IntStream.range(0, 5).filter(i -> limiter.tryAcquire("u-1")).count();

        assertThat(allowed).isEqualTo(3);
    }

    @Test
    void eachUserHasTheirOwnBucket() {
        IntStream.range(0, 3).forEach(i -> limiter.tryAcquire("u-1"));

        assertThat(limiter.tryAcquire("u-1")).isFalse();
        assertThat(limiter.tryAcquire("u-2")).isTrue();
    }

    @Test
    void theSweepKeepsBucketsStillRefillingSoAReconnectBuysNoBurst() {
        IntStream.range(0, 3).forEach(i -> limiter.tryAcquire("u-1"));

        limiter.sweep();

        assertThat(limiter.isTracked("u-1")).isTrue();
        assertThat(limiter.tryAcquire("u-1")).isFalse();
    }

    @Test
    void theSweepDropsBucketsBackAtFullCapacity() throws InterruptedException {
        var fast = limiter(Duration.ofMillis(10));
        try {
            fast.tryAcquire("u-1");
            Thread.sleep(100);

            fast.sweep();

            assertThat(fast.isTracked("u-1")).isFalse();
        } finally {
            fast.destroy();
        }
    }
}
