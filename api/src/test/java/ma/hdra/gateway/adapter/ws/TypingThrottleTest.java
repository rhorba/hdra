package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Story 2.3: one typing push per user and conversation per interval, on this node. */
class TypingThrottleTest {

    final AtomicLong nanos = new AtomicLong(1_000);
    final TypingThrottle throttle = new TypingThrottle(Duration.ofSeconds(3), nanos::get);

    @AfterEach
    void stop() {
        throttle.destroy();
    }

    @Test
    void theFirstPassesAndRepeatsWithinTheIntervalDoNot() {
        assertThat(throttle.tryAcquire("amina", "c1")).isTrue();

        advance(Duration.ofMillis(2_999));
        assertThat(throttle.tryAcquire("amina", "c1")).isFalse();
    }

    @Test
    void passesAgainOnceTheIntervalHasElapsedSinceTheLastPass() {
        throttle.tryAcquire("amina", "c1");
        advance(Duration.ofSeconds(2));
        throttle.tryAcquire("amina", "c1"); // dropped: does not restart the interval

        advance(Duration.ofSeconds(1));
        assertThat(throttle.tryAcquire("amina", "c1")).isTrue();
    }

    @Test
    void eachUserAndConversationHasItsOwnInterval() {
        assertThat(throttle.tryAcquire("amina", "c1")).isTrue();
        assertThat(throttle.tryAcquire("amina", "c2")).isTrue();
        assertThat(throttle.tryAcquire("youssef", "c1")).isTrue();
        // No separator confusion: "a" + "bc" is not "ab" + "c".
        assertThat(throttle.tryAcquire("a", "bc")).isTrue();
        assertThat(throttle.tryAcquire("ab", "c")).isTrue();
    }

    @Test
    void theSweepForgetsOnlyEntriesWhoseIntervalHasElapsed() {
        throttle.tryAcquire("amina", "c1");
        advance(Duration.ofSeconds(2));
        throttle.tryAcquire("youssef", "c1");
        advance(Duration.ofSeconds(1));

        throttle.sweep();

        assertThat(throttle.isTracked("amina", "c1")).isFalse();
        assertThat(throttle.isTracked("youssef", "c1")).isTrue();
        assertThat(throttle.tryAcquire("youssef", "c1")).isFalse();
    }

    private void advance(Duration by) {
        nanos.addAndGet(by.toNanos());
    }
}
