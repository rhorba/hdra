package ma.hdra.messaging.domain;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;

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
        Instant createdAt) {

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
                && Objects.equals(createdAt, that.createdAt);
    }

    @Override
    public int hashCode() {
        return 31
                        * Objects.hash(
                                conversationId, seq, senderId, senderDeviceId, clientMsgId, type, keyVersion, createdAt)
                + Arrays.hashCode(bodyEnc);
    }

    /** Ciphertext shown by length only. */
    @Override
    public String toString() {
        return "Message[conversationId=" + conversationId + ", seq=" + seq + ", senderId=" + senderId + ", clientMsgId="
                + clientMsgId + ", type=" + type + ", bodyEnc=" + bodyEnc.length + " bytes]";
    }
}
