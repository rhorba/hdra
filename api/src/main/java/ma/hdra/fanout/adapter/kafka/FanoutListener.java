package ma.hdra.fanout.adapter.kafka;

import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MessageStored;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * System design §flow step 4: one node of the {@code hdra-fanout} group takes each stored message, loads the members
 * who may see it (joined before it, database doc §3.6) and hands them to the gateway, which routes to their online devices (ADR-4). A record that keeps failing is retried
 * by Spring Kafka's default error handler, then skipped: the live push is lost, sync is not.
 */
@Component
class FanoutListener {

    static final String GROUP = "hdra-fanout";

    private final ConversationMembers members;
    private final LiveDelivery delivery;
    private final JsonMapper json;

    FanoutListener(ConversationMembers members, LiveDelivery delivery, JsonMapper json) {
        this.members = members;
        this.delivery = delivery;
        this.json = json;
    }

    @KafkaListener(id = "fanout", groupId = GROUP, topics = MessageStored.TOPIC)
    void onMessageStored(String value) {
        var event = json.readValue(value, MessageStored.class);
        delivery.deliver(event, members.recipientsOf(event.conversationId(), event.seq()));
    }
}
