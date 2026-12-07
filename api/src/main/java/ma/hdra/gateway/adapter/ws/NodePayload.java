package ma.hdra.gateway.adapter.ws;

import java.util.List;
import ma.hdra.messaging.MessageStored;
import ma.hdra.receipts.ReceiptAdvanced;

/**
 * What one node receives on {@code hdra:node:{id}}: the devices it holds, and exactly one of a stored message (with its
 * ciphertext), a receipt (story 2.2) or a typing notice (story 2.3).
 */
record NodePayload(List<Target> targets, MessageStored event, ReceiptAdvanced receipt, Typing typing) {

    record Target(String userId, String deviceId) {}

    record Typing(String conversationId, String userId) {}

    static NodePayload message(List<Target> targets, MessageStored event) {
        return new NodePayload(targets, event, null, null);
    }

    static NodePayload receipt(List<Target> targets, ReceiptAdvanced receipt) {
        return new NodePayload(targets, null, receipt, null);
    }

    static NodePayload typing(List<Target> targets, Typing typing) {
        return new NodePayload(targets, null, null, typing);
    }
}
