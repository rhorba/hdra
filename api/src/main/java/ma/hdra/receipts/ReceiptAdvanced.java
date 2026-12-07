package ma.hdra.receipts;

import ma.hdra.messaging.ReadCursors;

/**
 * Story 2.2, the module's public in-process event: a member's cursor moved. No Kafka topic (system design §Kafka):
 * cursors are durable in Mongo and sync is the source of truth. {@code deviceId} is the reporting device, which the
 * push skips.
 */
public record ReceiptAdvanced(
        String conversationId, String userId, String deviceId, long upToSeq, ReadCursors.Kind kind) {}
