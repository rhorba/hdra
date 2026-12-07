package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import ma.hdra.messaging.MessageSender;

/** Frames a client may send (system design §protocol, ADR-2). */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ClientFrame.Auth.class, name = "auth"),
    @JsonSubTypes.Type(value = ClientFrame.Ping.class, name = "ping"),
    @JsonSubTypes.Type(value = ClientFrame.Send.class, name = "send"),
    @JsonSubTypes.Type(value = ClientFrame.Receipt.class, name = "receipt"),
    @JsonSubTypes.Type(value = ClientFrame.Typing.class, name = "typing")
})
sealed interface ClientFrame {

    /** First frame on every socket, within the auth deadline; tokens never travel in the URL (security doc). */
    record Auth(
            @NotBlank @Size(max = 8_192) String accessToken,

            @NotNull @Pattern(regexp = "[A-Za-z0-9_-]{1,64}")
            String deviceId)
            implements ClientFrame {

        /** Frames are logged by type and size only; this keeps the token out of any accidental toString. */
        @Override
        public String toString() {
            return "Auth[deviceId=" + deviceId + "]";
        }
    }

    /**
     * A new message (story 1.4). Only TEXT until media in story 4.1. The sender is the socket's user, never a frame
     * field (security doc §1); {@code clientMsgId} makes retries safe. {@code messageType}, not {@code type}: that
     * name is the frame discriminator.
     */
    record Send(
            @NotBlank @Size(max = MessageSender.MAX_CLIENT_MSG_ID_CHARS)
            String clientMsgId,

            // Not pattern-checked here: a malformed id must answer NOT_MEMBER like an unknown one, so ids cannot be
            // probed.
            @NotBlank String conversationId,
            @NotNull @Pattern(regexp = "TEXT") String messageType,

            @NotBlank @Size(max = MessageSender.MAX_BODY_CHARS)
            String body)
            implements ClientFrame {

        /** Bodies are never logged (database doc §3.4). */
        @Override
        public String toString() {
            return "Send[clientMsgId=" + clientMsgId + ", conversationId=" + conversationId + "]";
        }
    }

    /**
     * Story 2.2: this device has delivered or read everything up to {@code upToSeq}. No reply, whatever the outcome
     * (system design §protocol). {@code kind} is a checked string, not the enum, so a bad value answers INVALID rather
     * than MALFORMED.
     */
    record Receipt(
            // Not pattern-checked, as in Send: a malformed id behaves like an unknown one.
            @NotBlank String conversationId,
            @NotNull @Min(1) Long upToSeq,
            @NotNull @Pattern(regexp = "DELIVERED|READ") String kind)
            implements ClientFrame {}

    /** Story 2.3: the user is typing here. Ephemeral, throttled, never answered; a non-member's is dropped. */
    record Typing(
            // Not pattern-checked, as in Send: a malformed id behaves like an unknown one.
            @NotBlank String conversationId) implements ClientFrame {}

    /** Heartbeat every 25 s (spike 0.4); answered with {@link ServerFrame.Pong}. */
    record Ping() implements ClientFrame {}
}
