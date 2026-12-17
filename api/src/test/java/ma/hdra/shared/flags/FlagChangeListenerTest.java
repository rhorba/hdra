package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.connection.DefaultMessage;
import org.springframework.data.redis.connection.Message;

/** Story 5.1: a change announced by any pod drops this pod's cached flags, and a failure never escapes. */
@ExtendWith(OutputCaptureExtension.class)
class FlagChangeListenerTest {

    final FeatureFlags flags = mock(FeatureFlags.class);
    final FlagChangeListener listener = new FlagChangeListener(flags);

    static Message message(String body) {
        return new DefaultMessage(
                RedisFlagChanges.CHANNEL.getBytes(StandardCharsets.UTF_8), body.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void anyMessageInvalidatesTheCache() {
        listener.onMessage(message("ai-summary"), null);

        verify(flags).invalidate();
    }

    @Test
    void aFailureIsLoggedAndSwallowedSoTheContainerKeepsListening(CapturedOutput output) {
        doThrow(new IllegalStateException("boom")).when(flags).invalidate();

        assertThatCode(() -> listener.onMessage(message("ai-summary"), null)).doesNotThrowAnyException();
        assertThat(output).contains("WARN").contains("Flag change not applied (IllegalStateException: boom)");
    }

    @Test
    void theChannelIsPrefixedLikeTheOtherHdraChannels() {
        assertThat(RedisFlagChanges.CHANNEL).isEqualTo("hdra:flags:changed");
    }
}
