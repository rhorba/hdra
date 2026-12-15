package ma.hdra.messaging;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

/**
 * Story 2.1, the module's public event: a message was stored and acked. Published to {@link #TOPIC}, keyed by
 * {@code conversationId}. It carries the ciphertext, never the plaintext (database doc §3.4, ADR-4): only the node that
 * pushes to the socket opens it, through {@link MessageBodies}. {@code media} is set for IMAGE messages only (story
 * 4.1); an event published before media existed reads back with none.
 *
 * <p>Story 4.4: a delete for everyone is published here too, as {@code messageType} DELETE with {@code targetSeq} (the
 * seq it deletes), no {@code bodyEnc} and no {@code senderDeviceId}: it comes over REST, from no device, so no device is
 * skipped as its origin and every device of the deleter gets it. {@code targetSeq} is null for every other type, and an
 * event published before 4.4 reads back with none.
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
        Instant createdAt,
        Media media,
        Long targetSeq) {

    /** Prefixed: Kafka is shared with Nuzul in prod (ADR-4). */
    public static final String TOPIC = "hdra.chat.messages";

    /**
     * What clients learn about an image (the wire shape everywhere): {@code id} is the media id, never the store key;
     * {@code mime} and {@code size} are what the store holds.
     */
    public record Media(String id, String mime, long size, int w, int h) {}

    /** A message as sent: TEXT, or IMAGE with {@code media}; not a DELETE event. */
    public MessageStored(
            String conversationId,
            long seq,
            String senderId,
            String senderDeviceId,
            String clientMsgId,
            String messageType,
            byte[] bodyEnc,
            int keyVersion,
            Instant createdAt,
            Media media) {
        this(
                conversationId,
                seq,
                senderId,
                senderDeviceId,
                clientMsgId,
                messageType,
                bodyEnc,
                keyVersion,
                createdAt,
                media,
                null);
    }

    /** An event without media (TEXT). */
    public MessageStored(
            String conversationId,
            long seq,
            String senderId,
            String senderDeviceId,
            String clientMsgId,
            String messageType,
            byte[] bodyEnc,
            int keyVersion,
            Instant createdAt) {
        this(
                conversationId,
                seq,
                senderId,
                senderDeviceId,
                clientMsgId,
                messageType,
                bodyEnc,
                keyVersion,
                createdAt,
                null);
    }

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
                && Objects.equals(createdAt, that.createdAt)
                && Objects.equals(media, that.media)
                && Objects.equals(targetSeq, that.targetSeq);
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
                                createdAt,
                                media,
                                targetSeq)
                + Arrays.hashCode(bodyEnc);
    }

    /** Ciphertext shown by length only. */
    @Override
    public String toString() {
        return "MessageStored[conversationId=" + conversationId + ", seq=" + seq + ", senderId=" + senderId
                + ", senderDeviceId=" + senderDeviceId + ", clientMsgId=" + clientMsgId + ", bodyEnc="
                + (bodyEnc == null ? 0 : bodyEnc.length) + " bytes"
                + (targetSeq == null ? "" : ", targetSeq=" + targetSeq) + "]";
    }
}
