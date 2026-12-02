package ma.hdra.gateway.adapter.ws;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

/** Frames a client may send (system design §protocol, ADR-2). Later stories add {@code send}, {@code receipt}, … */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = ClientFrame.Auth.class, name = "auth"),
    @JsonSubTypes.Type(value = ClientFrame.Ping.class, name = "ping")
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

    /** Heartbeat every 25 s (spike 0.4); answered with {@link ServerFrame.Pong}. */
    record Ping() implements ClientFrame {}
}
