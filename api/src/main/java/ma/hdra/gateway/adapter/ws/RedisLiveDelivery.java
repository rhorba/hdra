package ma.hdra.gateway.adapter.ws;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationChanged;
import ma.hdra.messaging.MessageStored;
import ma.hdra.receipts.ReceiptAdvanced;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Routes → devices grouped by node → one PUBLISH per node (ADR-4). Every node, this one included, receives its share
 * on its own channel, so there is one delivery path to test and to reason about. Story 6.3: each payload carries the
 * current trace, so the push on the receiving node continues it.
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
    private final TraceParents traceParents;

    RedisLiveDelivery(RouteTable routes, StringRedisTemplate redis, JsonMapper json, TraceParents traceParents) {
        this.routes = routes;
        this.redis = redis;
        this.json = json;
        this.traceParents = traceParents;
    }

    @Override
    public void deliver(MessageStored event, Collection<String> userIds) {
        targetsByNode(userIds, event.senderId(), event.senderDeviceId())
                .forEach((nodeId, targets) -> publish(nodeId, NodePayload.message(targets, event)));
    }

    @Override
    public void deliverReceipt(ReceiptAdvanced receipt, Collection<String> userIds) {
        targetsByNode(userIds, receipt.userId(), receipt.deviceId())
                .forEach((nodeId, targets) -> publish(nodeId, NodePayload.receipt(targets, receipt)));
    }

    @Override
    public void deliverConversationChanged(ConversationChanged change) {
        // Only the id travels: who else is or was a member is not told to anyone.
        var changed = new NodePayload.Changed(change.conversationId());
        targetsByNode(change.userIds(), null, null)
                .forEach((nodeId, targets) -> publish(nodeId, NodePayload.conversation(targets, changed)));
    }

    /** Story 2.3, inside the gateway only: the typist is never among {@code userIds}, so no origin device to skip. */
    void deliverTyping(String conversationId, String userId, Collection<String> userIds) {
        var typing = new NodePayload.Typing(conversationId, userId);
        targetsByNode(userIds, null, null)
                .forEach((nodeId, targets) -> publish(nodeId, NodePayload.typing(targets, typing)));
    }

    /** Every routed device of these users, grouped by node, except the one device the event came from. */
    private Map<String, List<NodePayload.Target>> targetsByNode(
            Collection<String> userIds, String originUserId, String originDeviceId) {
        Map<String, List<NodePayload.Target>> byNode = new TreeMap<>();
        routes.devicesOf(new LinkedHashSet<>(userIds))
                .forEach((userId, devices) -> devices.forEach((deviceId, nodeId) -> {
                    boolean origin = userId.equals(originUserId) && deviceId.equals(originDeviceId);
                    if (!origin) {
                        byNode.computeIfAbsent(nodeId, n -> new ArrayList<>())
                                .add(new NodePayload.Target(userId, deviceId));
                    }
                }));
        return byNode;
    }

    private void publish(String nodeId, NodePayload payload) {
        redis.convertAndSend(channel(nodeId), json.writeValueAsString(payload.traced(traceParents.current())));
    }
}
