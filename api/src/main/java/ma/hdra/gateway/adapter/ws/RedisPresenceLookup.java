package ma.hdra.gateway.adapter.ws;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import ma.hdra.gateway.PresenceLookup;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/** Online = a live {@code route:{userId}} device (its per-field TTL does the expiry); last seen from {@code lastseen:{userId}}. */
@Component
class RedisPresenceLookup implements PresenceLookup {

    private final StringRedisTemplate redis;

    RedisPresenceLookup(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Map<String, Status> statusOf(Collection<String> userIds) {
        var users = List.copyOf(new LinkedHashSet<>(userIds));
        List<Object> replies = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (var userId : users) {
                // HGETALL, not HLEN: HLEN may still count a device whose route field expired but is not yet reclaimed.
                connection.hashCommands().hGetAll(bytes(RouteTable.key(userId)));
                connection.stringCommands().get(bytes(RouteTable.lastSeenKey(userId)));
            }
            return null;
        });
        var statuses = new LinkedHashMap<String, Status>();
        for (int i = 0; i < users.size(); i++) {
            boolean online = replies.get(2 * i) instanceof Map<?, ?> devices && !devices.isEmpty();
            statuses.put(users.get(i), new Status(online, instant(replies.get(2 * i + 1))));
        }
        return statuses;
    }

    private static Instant instant(Object epochMillis) {
        if (epochMillis instanceof String millis) {
            try {
                return Instant.ofEpochMilli(Long.parseLong(millis));
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    private static byte[] bytes(String key) {
        return key.getBytes(StandardCharsets.UTF_8);
    }
}
