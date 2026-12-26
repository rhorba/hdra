package ma.hdra.gateway;

import java.util.Collection;
import ma.hdra.messaging.ConversationChanged;
import ma.hdra.messaging.MessageStored;
import ma.hdra.receipts.ReceiptAdvanced;

/**
 * Story 2.1, the gateway's public API: push to every online device of these users, wherever their sockets live
 * (ADR-4). The device the event came from is skipped: it already knows. Offline devices get it from sync.
 */
public interface LiveDelivery {

    /**
     * A stored message; the sending device has the ack. Story 4.4: a DELETE event has no sending device (it came over
     * REST), so every device of every user here gets it, the deleter's included.
     */
    void deliver(MessageStored event, Collection<String> userIds);

    /** Story 2.2: a cursor that moved; the reporting device is skipped, the reporter's other devices are not. */
    void deliverReceipt(ReceiptAdvanced receipt, Collection<String> userIds);

    /** Story 7.1: a group changed. It came over REST, from no device, so every device of its {@code userIds} hears it. */
    void deliverConversationChanged(ConversationChanged change);
}
