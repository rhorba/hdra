package ma.hdra.messaging;

import java.time.Instant;

/**
 * Story 1.4, the module's public send API (the gateway calls it). {@code senderId} must come from the authenticated
 * session, never from a frame (security doc §1). Retrying a {@code clientMsgId} returns the original ack.
 */
public interface MessageSender {

    int MAX_BODY_CHARS = 4_000;
    int MAX_CLIENT_MSG_ID_CHARS = 64;

    /**
     * Story 4.4: the server keys each DELETE event {@code delete:<targetSeq>} in the dedupe index, so a send whose
     * {@code clientMsgId} starts with this is INVALID: it could block a delete, or be acked with the event's seq.
     */
    String RESERVED_CLIENT_MSG_ID_PREFIX = "delete:";

    /** Story 4.1: largest width or height an image may claim. */
    int MAX_IMAGE_SIDE = 16_384;

    /** Story 4.1: the canonical form {@code UUID.toString()} gives, the only one presign hands out. */
    String MEDIA_ID_PATTERN = "[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}";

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

    /** What a message carries. Values are checked by {@link #send}, which answers INVALID for a bad one. */
    sealed interface Content {

        /** 1–{@value #MAX_BODY_CHARS} characters, not blank. */
        record Text(String body) implements Content {

            /** Bodies are never logged (database doc §3.4). */
            @Override
            public String toString() {
                return "Text[" + (body == null ? "null" : body.length() + " chars") + "]";
            }
        }

        /**
         * Story 4.1: an image uploaded through presign into the same conversation. {@code w}/{@code h} are the client's
         * claim (1–{@value #MAX_IMAGE_SIDE}); the type and size are taken from the store, never from the client.
         */
        record Image(String mediaId, int w, int h) implements Content {}
    }

    Result send(String senderId, String senderDeviceId, String conversationId, String clientMsgId, Content content);
}
