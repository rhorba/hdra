package ma.hdra.messaging.domain;

import java.time.Instant;

/** A stored message (system design §MongoDB collections). The body exists here only as ciphertext. */
public record Message(
        String conversationId,
        long seq,
        String senderId,
        String senderDeviceId,
        String clientMsgId,
        MessageType type,
        byte[] bodyEnc,
        int keyVersion,
        Instant createdAt) {}
