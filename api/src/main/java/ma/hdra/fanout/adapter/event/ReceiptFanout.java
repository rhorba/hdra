package ma.hdra.fanout.adapter.event;

import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.receipts.ReceiptAdvanced;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Story 2.2: a moved cursor goes to the members who can see message {@code upToSeq} (joined before it, database doc
 * §3.6), on all their online devices but the reporting one. In-process and synchronous: no Kafka topic, because the
 * cursor is already durable and a missed push is repaired by sync (system design §Kafka). A failure here is logged by
 * the recorder, never returned to the client.
 */
@Component
class ReceiptFanout {

    private final ConversationMembers members;
    private final LiveDelivery delivery;

    ReceiptFanout(ConversationMembers members, LiveDelivery delivery) {
        this.members = members;
        this.delivery = delivery;
    }

    @EventListener
    void onReceiptAdvanced(ReceiptAdvanced receipt) {
        delivery.deliverReceipt(receipt, members.recipientsOf(receipt.conversationId(), receipt.upToSeq()));
    }
}
