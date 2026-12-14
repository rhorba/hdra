package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import ma.hdra.shared.ratelimit.RateLimiter;
import org.junit.jupiter.api.Test;

/** Story 4.3: sends draw on the shared limiter's {@code send} scope. */
class SendRateLimiterTest {

    final RateLimiter shared = mock(RateLimiter.class);
    final SendRateLimiter limiter = new SendRateLimiter(shared);

    @Test
    void asksTheSendScopeForThisUser() {
        when(shared.tryAcquire("send", "u-1")).thenReturn(new RateLimiter.Decision(true, Duration.ZERO));
        when(shared.tryAcquire("send", "u-2")).thenReturn(new RateLimiter.Decision(false, Duration.ofMillis(500)));

        assertThat(limiter.tryAcquire("u-1")).isTrue();
        assertThat(limiter.tryAcquire("u-2")).isFalse();
    }
}
