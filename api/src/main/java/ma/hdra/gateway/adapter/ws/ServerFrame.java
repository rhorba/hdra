package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import ma.hdra.messaging.MessageStored;

/** Frames the server sends (system design §protocol, ADR-2). */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ServerFrame.Authenticated.class, name = "authenticated"),
    @JsonSubTypes.Type(value = ServerFrame.Pong.class, name = "pong"),
    @JsonSubTypes.Type(value = ServerFrame.Ack.class, name = "ack"),
    @JsonSubTypes.Type(value = ServerFrame.Error.class, name = "error"),
    @JsonSubTypes.Type(value = ServerFrame.Msg.class, name = "msg"),
    @JsonSubTypes.Type(value = ServerFrame.Receipt.class, name = "receipt"),
    @JsonSubTypes.Type(value = ServerFrame.Typing.class, name = "typing"),
    @JsonSubTypes.Type(value = ServerFrame.Conversation.class, name = "conversation")
})
sealed interface ServerFrame {

    /** Reply to a valid {@code auth}: the socket now speaks for this user and device. */
    record Authenticated(String userId) implements ServerFrame {}

    record Pong() implements ServerFrame {}

    /** The message is stored (story 1.4); {@code serverTs} is epoch milliseconds. */
    record Ack(String clientMsgId, long seq, long serverTs) implements ServerFrame {}

    /**
     * A message for this device (story 2.1); {@code serverTs} is epoch milliseconds. IMAGE messages (story 4.1) carry
     * {@code media} and an empty body; for TEXT the field is left out. Story 4.4: a DELETE event carries
     * {@code targetSeq} (the seq it deleted) and an empty body; for every other type the field is left out.
     */
    record Msg(
            String conversationId,
            long seq,
            String senderId,
            String clientMsgId,
            String messageType,
            String body,
            long serverTs,
            @JsonInclude(JsonInclude.Include.NON_NULL) MessageStored.Media media,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long targetSeq)
            implements ServerFrame {

        /** Plaintext is never logged (database doc §3.4). */
        @Override
        public String toString() {
            return "Msg[conversationId=" + conversationId + ", seq=" + seq + ", body=" + body.length() + " chars]";
        }
    }

    /** Story 2.2: {@code userId} has delivered or read everything up to {@code upToSeq}. */
    record Receipt(String conversationId, String userId, long upToSeq, String kind) implements ServerFrame {}

    /** Story 2.3: {@code userId} is typing in {@code conversationId}; clients hide it after 5 s without another. */
    record Typing(String conversationId, String userId) implements ServerFrame {}

    /**
     * Story 7.1: this group was created, or its members or roles changed; the client re-reads its list over REST, where
     * membership is checked. Also sent to someone just removed.
     */
    record Conversation(String conversationId) implements ServerFrame {}

    /** {@code clientMsgId} ties an error to a {@code send} (story 1.4); absent for protocol errors. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Error(String clientMsgId, String code) implements ServerFrame {

        static Error of(FrameCodec.Reason reason) {
            return new Error(null, reason.name());
        }
    }
}
