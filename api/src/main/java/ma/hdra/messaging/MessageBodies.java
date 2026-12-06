package ma.hdra.messaging;

import java.util.Optional;

/** Story 2.1, public API: the gateway opens a {@link MessageStored} body only at the last hop, in memory. */
public interface MessageBodies {

    /** Empty when the body was tampered with, is malformed, or was sealed by an unknown key. */
    Optional<String> open(String conversationId, byte[] bodyEnc, int keyVersion);
}
