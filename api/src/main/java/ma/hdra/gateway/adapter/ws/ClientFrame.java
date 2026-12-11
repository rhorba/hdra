package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Optional;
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
     * A new message (story 1.4): TEXT with a {@code body}, or IMAGE (story 4.1) with the {@code mediaId} from presign and
     * the image's {@code w}/{@code h}, and no body or an empty one. The sender is the socket's user, never a frame field
     * (security doc §1); {@code clientMsgId} makes retries safe. {@code messageType}, not {@code type}: that name is the
     * frame discriminator.
     *
     * <p>Only the frame's outline is Bean-Validated here. Which fields go with which type is {@link #content()}'s job,
     * and the values (blank text, media id shape, dimensions) are the send service's, so those errors carry the
     * {@code clientMsgId} and the client can mark that one message failed.
     */
    record Send(
            @NotBlank @Size(max = MessageSender.MAX_CLIENT_MSG_ID_CHARS)
            String clientMsgId,

            // Not pattern-checked here: a malformed id must answer NOT_MEMBER like an unknown one, so ids cannot be
            // probed.
            @NotBlank String conversationId,
            @NotNull @Pattern(regexp = "TEXT|IMAGE") String messageType,
            @Size(max = MessageSender.MAX_BODY_CHARS) String body,
            @Size(max = 64) String mediaId,
            Integer w,
            Integer h)
            implements ClientFrame {

        /** Empty when the fields do not fit {@code messageType}: media fields on TEXT, text or a missing field on IMAGE. */
        Optional<MessageSender.Content> content() {
            if ("TEXT".equals(messageType)) {
                return mediaId == null && w == null && h == null
                        ? Optional.of(new MessageSender.Content.Text(body))
                        : Optional.empty();
            }
            boolean noText = body == null || body.isEmpty();
            return noText && mediaId != null && w != null && h != null
                    ? Optional.of(new MessageSender.Content.Image(mediaId, w, h))
                    : Optional.empty();
        }

        /** Bodies are never logged (database doc §3.4). */
        @Override
        public String toString() {
            return "Send[clientMsgId=" + clientMsgId + ", conversationId=" + conversationId + ", messageType="
                    + messageType + "]";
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
