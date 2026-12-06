package ma.hdra.gateway.adapter.ws;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.MessageStored;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Routes → devices grouped by node → one PUBLISH per node (ADR-4). Every node, this one included, receives its share
 * on its own channel, so there is one delivery path to test and to reason about.
 */
@Component
class RedisLiveDelivery implements LiveDelivery {

    /** Prefixed: pub/sub ignores the DB index and Redis is shared with Nuzul (database doc §5). */
    static String channel(String nodeId) {
        return "hdra:node:" + nodeId;
    }

    private final RouteTable routes;
    private final StringRedisTemplate redis;
    private final JsonMapper json;

    RedisLiveDelivery(RouteTable routes, StringRedisTemplate redis, JsonMapper json) {
        this.routes = routes;
        this.redis = redis;
        this.json = json;
    }

    @Override
    public void deliver(MessageStored event, Collection<String> userIds) {
        Map<String, List<NodePayload.Target>> byNode = new TreeMap<>();
        routes.devicesOf(new LinkedHashSet<>(userIds))
                .forEach((userId, devices) -> devices.forEach((deviceId, nodeId) -> {
                    boolean sendingDevice = userId.equals(event.senderId()) && deviceId.equals(event.senderDeviceId());
                    if (!sendingDevice) {
                        byNode.computeIfAbsent(nodeId, n -> new ArrayList<>())
                                .add(new NodePayload.Target(userId, deviceId));
                    }
                }));
        byNode.forEach((nodeId, targets) ->
                redis.convertAndSend(channel(nodeId), json.writeValueAsString(new NodePayload(targets, event))));
    }
}
