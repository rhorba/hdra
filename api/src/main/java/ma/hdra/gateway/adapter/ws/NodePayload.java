package ma.hdra.gateway.adapter.ws;

import java.util.List;
import ma.hdra.messaging.MessageStored;
import ma.hdra.receipts.ReceiptAdvanced;

/**
 * What one node receives on {@code hdra:node:{id}}: the devices it holds, and exactly one of a stored message (with its
 * ciphertext) or a receipt (story 2.2).
 */
record NodePayload(List<Target> targets, MessageStored event, ReceiptAdvanced receipt) {

    record Target(String userId, String deviceId) {}

    static NodePayload message(List<Target> targets, MessageStored event) {
        return new NodePayload(targets, event, null);
    }

    static NodePayload receipt(List<Target> targets, ReceiptAdvanced receipt) {
        return new NodePayload(targets, null, receipt);
    }
}
