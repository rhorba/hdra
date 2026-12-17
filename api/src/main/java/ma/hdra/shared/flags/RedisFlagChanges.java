package ma.hdra.shared.flags;

import org.springframework.data.redis.core.StringRedisTemplate;

/** Story 5.1: a flag change goes to every pod as one PUBLISH of the flag's name on {@link #CHANNEL}. */
class RedisFlagChanges implements FlagChangePublisher {

    /** Prefixed like {@code hdra:node:{id}}: pub/sub ignores the DB index and Redis is shared with Nuzul. */
    static final String CHANNEL = "hdra:flags:changed";

    private final StringRedisTemplate redis;

    RedisFlagChanges(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public void publish(String name) {
        redis.convertAndSend(CHANNEL, name);
    }
}
