package ma.hdra.messaging;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

/**
 * Story 2.1, the module's public event: a message was stored and acked. Published to {@link #TOPIC}, keyed by
 * {@code conversationId}. It carries the ciphertext, never the plaintext (database doc §3.4, ADR-4): only the node that
 * pushes to the socket opens it, through {@link MessageBodies}.
 */
public record MessageStored(
        String conversationId,
        long seq,
        String senderId,
        String senderDeviceId,
        String clientMsgId,
        String messageType,
        byte[] bodyEnc,
        int keyVersion,
        Instant createdAt) {

    /** Prefixed: Kafka is shared with Nuzul in prod (ADR-4). */
    public static final String TOPIC = "hdra.chat.messages";

    @Override
    public boolean equals(Object other) {
        return other instanceof MessageStored that
                && seq == that.seq
                && keyVersion == that.keyVersion
                && Objects.equals(conversationId, that.conversationId)
                && Objects.equals(senderId, that.senderId)
                && Objects.equals(senderDeviceId, that.senderDeviceId)
                && Objects.equals(clientMsgId, that.clientMsgId)
                && Objects.equals(messageType, that.messageType)
                && Arrays.equals(bodyEnc, that.bodyEnc)
                && Objects.equals(createdAt, that.createdAt);
    }

    @Override
    public int hashCode() {
        return 31
                        * Objects.hash(
                                conversationId,
                                seq,
                                senderId,
                                senderDeviceId,
                                clientMsgId,
                                messageType,
                                keyVersion,
                                createdAt)
                + Arrays.hashCode(bodyEnc);
    }

    /** Ciphertext shown by length only. */
    @Override
    public String toString() {
        return "MessageStored[conversationId=" + conversationId + ", seq=" + seq + ", senderId=" + senderId
                + ", senderDeviceId=" + senderDeviceId + ", clientMsgId=" + clientMsgId + ", bodyEnc="
                + (bodyEnc == null ? 0 : bodyEnc.length) + " bytes]";
    }
}
