package ma.hdra.gateway.adapter.ws;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

/**
 * {@code route:{userId}}: deviceId → nodeId, each device with its own TTL (database doc §5). Claimed on auth under
 * the per-user device cap (story 4.3) and refreshed on every ping, so a node that dies stops receiving pushes within
 * the TTL; removed on close only while it still names this node, so a device that already reconnected elsewhere keeps
 * its new route.
 */
@Component
class RouteTable {

    /** How long {@code lastseen:{userId}} outlives the user's last connection (story 2.3). */
    static final Duration LAST_SEEN_TTL = Duration.ofDays(30);

    /**
     * HSET + per-field HEXPIRE (Redis ≥ 7.4) in one step, so a route never exists without its expiry; the same step
     * stamps last seen (story 2.3), so a node that dies leaves it at most one ping interval stale.
     */
    private static final RedisScript<Long> ASSIGN = RedisScript.of("""
            redis.call('SET', KEYS[2], ARGV[4], 'EX', ARGV[5])
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
            return redis.call('HEXPIRE', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[1])[1]
            """, Long.class);

    /**
     * Story 4.3: {@link #ASSIGN}, but only for a device already routed or while the user has fewer than ARGV[6] live
     * devices; otherwise nothing is written. One script, so two concurrent new devices cannot both take the last slot.
     * HLEN still counts a field whose TTL has passed until Redis reclaims it, so at the cap HKEYS (which skips those)
     * has the last word.
     */
    private static final RedisScript<Long> CLAIM = RedisScript.of("""
            if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
              local max = tonumber(ARGV[6])
              if redis.call('HLEN', KEYS[1]) >= max and #redis.call('HKEYS', KEYS[1]) >= max then
                return 0
              end
            end
            redis.call('SET', KEYS[2], ARGV[4], 'EX', ARGV[5])
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
            redis.call('HEXPIRE', KEYS[1], ARGV[3], 'FIELDS', 1, ARGV[1])
            return 1
            """, Long.class);

    /** Stamps last seen, then compare-and-delete: only this node's own route for the device. */
    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            redis.call('SET', KEYS[2], ARGV[3], 'EX', ARGV[4])
            if redis.call('HGET', KEYS[1], ARGV[1]) == ARGV[2] then
              return redis.call('HDEL', KEYS[1], ARGV[1])
            end
            return 0
            """, Long.class);

    private final StringRedisTemplate redis;
    private final String nodeId;
    private final String ttlSeconds;
    private final String maxDevices;

    RouteTable(StringRedisTemplate redis, @Value("${hdra.node-id}") String nodeId, GatewayProperties properties) {
        this.redis = redis;
        this.nodeId = nodeId;
        this.ttlSeconds = String.valueOf(Math.max(1, properties.routeTtl().toSeconds()));
        this.maxDevices = String.valueOf(properties.maxSocketsPerUser());
    }

    String nodeId() {
        return nodeId;
    }

    void assign(String userId, String deviceId) {
        redis.execute(
                ASSIGN, List.of(key(userId), lastSeenKey(userId)), deviceId, nodeId, ttlSeconds, now(), lastSeenTtl());
    }

    /**
     * Auth: {@link #assign} under the per-user device cap (story 4.3).
     *
     * @return false, having written nothing, if the user already has the maximum of other live devices
     */
    boolean claim(String userId, String deviceId) {
        Long claimed = redis.execute(
                CLAIM,
                List.of(key(userId), lastSeenKey(userId)),
                deviceId,
                nodeId,
                ttlSeconds,
                now(),
                lastSeenTtl(),
                maxDevices);
        return claimed != null && claimed == 1L;
    }

    void release(String userId, String deviceId) {
        redis.execute(RELEASE, List.of(key(userId), lastSeenKey(userId)), deviceId, nodeId, now(), lastSeenTtl());
    }

    /**
     * userId → (deviceId → nodeId) for all these users in one pipelined round trip, not one per member (a group has
     * up to 256). Expired devices are already gone; users with no device are absent.
     */
    @SuppressWarnings("unchecked")
    Map<String, Map<String, String>> devicesOf(Collection<String> userIds) {
        var users = List.copyOf(userIds);
        List<Object> replies = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (var userId : users) {
                connection.hashCommands().hGetAll(key(userId).getBytes(StandardCharsets.UTF_8));
            }
            return null;
        });
        var routes = new LinkedHashMap<String, Map<String, String>>();
        for (int i = 0; i < users.size(); i++) {
            if (replies.get(i) instanceof Map<?, ?> devices && !devices.isEmpty()) {
                routes.put(users.get(i), (Map<String, String>) devices);
            }
        }
        return routes;
    }

    static String key(String userId) {
        return "route:" + userId;
    }

    /** Epoch milliseconds of the user's last auth, ping or close on any device. */
    static String lastSeenKey(String userId) {
        return "lastseen:" + userId;
    }

    private static String now() {
        return String.valueOf(System.currentTimeMillis());
    }

    private static String lastSeenTtl() {
        return String.valueOf(LAST_SEEN_TTL.toSeconds());
    }
}
