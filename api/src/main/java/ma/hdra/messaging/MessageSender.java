package ma.hdra.messaging;

import java.time.Instant;

/**
 * Story 1.4, the module's public send API (the gateway calls it). {@code senderId} must come from the authenticated
 * session, never from a frame (security doc §1). Retrying a {@code clientMsgId} returns the original ack.
 */
public interface MessageSender {

    int MAX_BODY_CHARS = 4_000;
    int MAX_CLIENT_MSG_ID_CHARS = 64;

    /** {@code NOT_MEMBER} also covers an unknown conversation, so ids cannot be probed. */
    enum Reason {
        NOT_MEMBER,
        INVALID
    }

    sealed interface Result {

        /** Sent only after the insert is acknowledged (database doc §3.2). */
        record Ack(long seq, Instant serverTs) implements Result {}

        record Rejected(Reason reason) implements Result {}
    }

    Result send(String senderId, String senderDeviceId, String conversationId, String clientMsgId, String body);
}
