package ma.hdra.shared.flags;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;

/**
 * Story 5.1: any message on {@link RedisFlagChanges#CHANNEL} (this pod's own included) drops the cached flags; the
 * payload is not needed for that. Nothing escapes, so one bad message never stops the listener container.
 */
class FlagChangeListener implements MessageListener {

    private static final Logger log = LoggerFactory.getLogger(FlagChangeListener.class);

    private final FeatureFlags flags;

    FlagChangeListener(FeatureFlags flags) {
        this.flags = flags;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        try {
            flags.invalidate();
        } catch (RuntimeException e) {
            log.warn(
                    "Flag change not applied ({}: {}); the cache TTL catches up",
                    e.getClass().getSimpleName(),
                    e.getMessage());
        }
    }
}
