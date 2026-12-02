package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

/** Frames the server sends (system design §protocol, ADR-2). */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ServerFrame.Authenticated.class, name = "authenticated"),
    @JsonSubTypes.Type(value = ServerFrame.Pong.class, name = "pong"),
    @JsonSubTypes.Type(value = ServerFrame.Error.class, name = "error")
})
sealed interface ServerFrame {

    /** Reply to a valid {@code auth}: the socket now speaks for this user and device. */
    record Authenticated(String userId) implements ServerFrame {}

    record Pong() implements ServerFrame {}

    /** {@code clientMsgId} ties an error to a {@code send} (story 1.4); absent for protocol errors. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    record Error(String clientMsgId, String code) implements ServerFrame {

        static Error of(FrameCodec.Reason reason) {
            return new Error(null, reason.name());
        }
    }
}
