package ma.hdra.fanout.adapter.event;

import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Story 7.1: tells every online device of the members, before and after the change, that a group changed. On its own
 * virtual thread, as receipts are: a slow or missing Redis never holds up or fails the request that made the change.
 */
@Component
class ConversationFanout {

    private static final Logger log = LoggerFactory.getLogger(ConversationFanout.class);

    private final LiveDelivery delivery;

    ConversationFanout(LiveDelivery delivery) {
        this.delivery = delivery;
    }

    @EventListener
    void onConversationChanged(ConversationChanged change) {
        Thread.ofVirtual().name("conversation-fanout").start(() -> push(change));
    }

    private void push(ConversationChanged change) {
        try {
            delivery.deliverConversationChanged(change);
        } catch (RuntimeException e) {
            log.warn("conversation push failed: {}", e.getClass().getSimpleName());
        }
    }
}
