package ma.hdra.gateway.adapter.ws;

import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * {@code route:{userId}}: deviceId → nodeId, each device with its own TTL (database doc §5). Set on auth and on every
 * ping, so a node that dies stops receiving pushes within the TTL; removed on close only while it still names this
 * node, so a device that already reconnected elsewhere keeps its new route.
 */
@Component
class RouteTable {

    /** HSET + per-field HEXPIRE (Redis ≥ 7.4) in one step, so a route never exists without its expiry. */
    private static final RedisScript<Long> ASSIGN = RedisScript.of("""
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
            return redis.call('HEXPIRE', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[1])[1]
            """, Long.class);

    /** Compare-and-delete: only this node's own route for the device. */
    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            if redis.call('HGET', KEYS[1], ARGV[1]) == ARGV[2] then
              return redis.call('HDEL', KEYS[1], ARGV[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String nodeId;
    private final String ttlSeconds;

    RouteTable(StringRedisTemplate redis, @Value("${hdra.node-id}") String nodeId, GatewayProperties properties) {
        this.redis = redis;
        this.nodeId = nodeId;
        this.ttlSeconds = String.valueOf(Math.max(1, properties.routeTtl().toSeconds()));
    }

    String nodeId() {
        return nodeId;
    }

    void assign(String userId, String deviceId) {
        redis.execute(ASSIGN, List.of(key(userId)), deviceId, nodeId, ttlSeconds);
    }

    void release(String userId, String deviceId) {
        redis.execute(RELEASE, List.of(key(userId)), deviceId, nodeId);
    }

    /** deviceId → nodeId; expired devices are already gone. */
    Map<String, String> devicesOf(String userId) {
        return redis.<String, String>opsForHash().entries(key(userId)).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, Map.Entry::getValue));
    }

    private static String key(String userId) {
        return "route:" + userId;
    }
}
