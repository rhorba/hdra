package ma.hdra.gateway.adapter.ws;

import jakarta.validation.Validator;
import java.nio.charset.StandardCharsets;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.exc.InvalidTypeIdException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Text ↔ frame. Every inbound frame is size-checked, parsed and Bean-Validated before the handler sees it
 * (security doc §4). The protocol owns its mapper so REST serialization settings can never change the wire format.
 */
@Component
class FrameCodec {

    /** Security doc §1: max frame 16 KB. The container buffer enforces it first; this is the backstop. */
    static final int MAX_FRAME_BYTES = 16 * 1024;

    enum Reason {
        MALFORMED,
        UNKNOWN_TYPE,
        INVALID,
        TOO_LARGE
    }

    /** A frame the server refuses; carries no frame content, so it is safe to log. */
    static final class FrameRejected extends RuntimeException {

        private final Reason reason;

        FrameRejected(Reason reason) {
            super(reason.name(), null, false, false);
            this.reason = reason;
        }

        Reason reason() {
            return reason;
        }
    }

    // Unknown fields are ignored so a newer client can still talk to an older node mid-rollout.
    private final JsonMapper mapper = JsonMapper.builder()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
            .build();
    private final Validator validator;

    FrameCodec(Validator validator) {
        this.validator = validator;
    }

    ClientFrame decode(String text) {
        if (text.length() > MAX_FRAME_BYTES || text.getBytes(StandardCharsets.UTF_8).length > MAX_FRAME_BYTES) {
            throw new FrameRejected(Reason.TOO_LARGE);
        }
        ClientFrame frame;
        try {
            frame = mapper.readValue(text, ClientFrame.class);
        } catch (InvalidTypeIdException e) {
            throw new FrameRejected(Reason.UNKNOWN_TYPE);
        } catch (JacksonException e) {
            throw new FrameRejected(Reason.MALFORMED);
        }
        if (frame == null) {
            throw new FrameRejected(Reason.MALFORMED);
        }
        if (!validator.validate(frame).isEmpty()) {
            throw new FrameRejected(Reason.INVALID);
        }
        return frame;
    }

    String encode(ServerFrame frame) {
        return mapper.writerFor(ServerFrame.class).writeValueAsString(frame);
    }
}
