package ma.hdra.receipts;

import ma.hdra.messaging.ReadCursors;

/** Story 2.2, public API: records a receipt a device reported and fans it out when a cursor moved. */
public interface ReceiptRecorder {

    /**
     * Raises the user's cursor through {@link ReadCursors}; a move is published as {@link ReceiptAdvanced}. Nothing
     * happens, and nothing is reported back, for a non-member, an unknown conversation or a seq past {@code lastSeq},
     * so conversation ids cannot be probed. Storage failures propagate; fan-out failures never do, because the cursor
     * is already durable and sync repairs a missed push.
     */
    void record(String userId, String deviceId, String conversationId, long upToSeq, ReadCursors.Kind kind);
}
