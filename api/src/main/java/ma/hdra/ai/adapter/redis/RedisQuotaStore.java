package ma.hdra.ai.adapter.redis;

import java.time.Duration;
import java.util.List;
import ma.hdra.ai.application.QuotaStore;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;

/** Story 5.2: the daily summary counts in Redis (database doc §5), so every node sees the same allowance. */
public class RedisQuotaStore implements QuotaStore {

    /**
     * INCR only below the limit (ARGV[2]), else -1 and nothing written; for a new key EXPIRE in the same step, so a key
     * is never left without its expiry.
     */
    private static final RedisScript<Long> INCREMENT = RedisScript.of("""
            local n = tonumber(redis.call('GET', KEYS[1]) or '0')
            if n >= tonumber(ARGV[2]) then return -1 end
            n = redis.call('INCR', KEYS[1])
            if n == 1 then redis.call('EXPIRE', KEYS[1], ARGV[1]) end
            return n
            """, Long.class);

    private final StringRedisTemplate redis;

    public RedisQuotaStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public boolean tryIncrement(String key, Duration ttl, int limit) {
        Long count = redis.execute(INCREMENT, List.of(key), Long.toString(ttl.toSeconds()), Integer.toString(limit));
        if (count == null) {
            throw new IllegalStateException("the quota script returned nothing");
        }
        return count > 0;
    }

    @Override
    public void decrement(String key) {
        redis.opsForValue().decrement(key);
    }
}
