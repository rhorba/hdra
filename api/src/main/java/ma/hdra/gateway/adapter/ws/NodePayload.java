package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;
import ma.hdra.messaging.MessageStored;
import ma.hdra.receipts.ReceiptAdvanced;

/**
 * What one node receives on {@code hdra:node:{id}}: the devices it holds, and exactly one of a stored message (with its
 * ciphertext), a receipt (story 2.2), a typing notice (story 2.3) or a changed group (story 7.1).
 *
 * <p>Story 6.3: {@code traceparent} is the W3C trace context it was published in, so the push continues the sender's
 * trace; {@code null} when there was none. During a rolling update both directions read: a payload without the field
 * leaves it {@code null}, and an older node ignores it (unknown properties are ignored, here and by Boot's mapper).
 */
@JsonIgnoreProperties(ignoreUnknown = true)
record NodePayload(
        List<Target> targets,
        MessageStored event,
        ReceiptAdvanced receipt,
        Typing typing,
        Changed conversation,
        String traceparent) {

    record Target(String userId, String deviceId) {}

    record Typing(String conversationId, String userId) {}

    record Changed(String conversationId) {}

    static NodePayload message(List<Target> targets, MessageStored event) {
        return new NodePayload(targets, event, null, null, null, null);
    }

    static NodePayload receipt(List<Target> targets, ReceiptAdvanced receipt) {
        return new NodePayload(targets, null, receipt, null, null, null);
    }

    static NodePayload typing(List<Target> targets, Typing typing) {
        return new NodePayload(targets, null, null, typing, null, null);
    }

    static NodePayload conversation(List<Target> targets, Changed conversation) {
        return new NodePayload(targets, null, null, null, conversation, null);
    }

    /** This payload, published in the trace {@code traceparent} names ({@code null}: none). */
    NodePayload traced(String traceparent) {
        return new NodePayload(targets, event, receipt, typing, conversation, traceparent);
    }
}
