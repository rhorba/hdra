package ma.hdra.shared.flags;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

/** Story 5.1: a change is published as the bare flag name on {@code hdra:flags:changed}. */
class RedisFlagChangesTest {

    @Test
    void publishesTheFlagNameOnTheFlagsChannel() {
        var redis = mock(StringRedisTemplate.class);

        new RedisFlagChanges(redis).publish("ai-summary");

        verify(redis).convertAndSend("hdra:flags:changed", "ai-summary");
    }
}
