package ma.hdra.messaging.domain;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

/**
 * A stored message (system design §MongoDB collections). The body exists here only as ciphertext. {@code media} is set
 * for IMAGE messages only (story 4.1), whose body is the sealed empty string.
 */
public record Message(
        String conversationId,
        long seq,
        String senderId,
        String senderDeviceId,
        String clientMsgId,
        MessageType type,
        byte[] bodyEnc,
        int keyVersion,
        Instant createdAt,
        MessageMedia media) {

    /** A message without media (TEXT, SYSTEM). */
    public Message(
            String conversationId,
            long seq,
            String senderId,
            String senderDeviceId,
            String clientMsgId,
            MessageType type,
            byte[] bodyEnc,
            int keyVersion,
            Instant createdAt) {
        this(conversationId, seq, senderId, senderDeviceId, clientMsgId, type, bodyEnc, keyVersion, createdAt, null);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Message that
                && seq == that.seq
                && keyVersion == that.keyVersion
                && Objects.equals(conversationId, that.conversationId)
                && Objects.equals(senderId, that.senderId)
                && Objects.equals(senderDeviceId, that.senderDeviceId)
                && Objects.equals(clientMsgId, that.clientMsgId)
                && type == that.type
                && Arrays.equals(bodyEnc, that.bodyEnc)
                && Objects.equals(createdAt, that.createdAt)
                && Objects.equals(media, that.media);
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
                                type,
                                keyVersion,
                                createdAt,
                                media)
                + Arrays.hashCode(bodyEnc);
    }

    /** Ciphertext shown by length only; the media record holds ids and sizes, no content. */
    @Override
    public String toString() {
        return "Message[conversationId=" + conversationId + ", seq=" + seq + ", senderId=" + senderId + ", clientMsgId="
                + clientMsgId + ", type=" + type + ", bodyEnc=" + bodyEnc.length + " bytes"
                + (media == null ? "" : ", media=" + media) + "]";
    }
}
