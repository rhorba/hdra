package ma.hdra.fanout.adapter.event;

import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.receipts.ReceiptAdvanced;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Story 2.2: a moved cursor goes to the members who can see message {@code upToSeq} (joined before it, database doc
 * §3.6), on all their online devices but the reporting one. In-process: no Kafka topic, because the cursor is already
 * durable and a missed push is repaired by sync (system design §Kafka). The push runs on its own virtual thread, so a
 * slow Redis never holds up the reporting socket's next frames (review 2.2); clients apply receipts with max(), so the
 * order between pushes does not matter.
 */
@Component
class ReceiptFanout {

    private static final Logger log = LoggerFactory.getLogger(ReceiptFanout.class);

    private final ConversationMembers members;
    private final LiveDelivery delivery;

    ReceiptFanout(ConversationMembers members, LiveDelivery delivery) {
        this.members = members;
        this.delivery = delivery;
    }

    @EventListener
    void onReceiptAdvanced(ReceiptAdvanced receipt) {
        Thread.ofVirtual().name("receipt-fanout").start(() -> push(receipt));
    }

    private void push(ReceiptAdvanced receipt) {
        try {
            delivery.deliverReceipt(receipt, members.recipientsOf(receipt.conversationId(), receipt.upToSeq()));
        } catch (RuntimeException e) {
            log.warn("receipt push failed: {}", e.getClass().getSimpleName());
        }
    }
}
