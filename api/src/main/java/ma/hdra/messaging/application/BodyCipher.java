package ma.hdra.messaging.application;

/**
 * Encrypts message bodies at rest (database doc §3.4). The conversation id is bound to the ciphertext, so a body
 * copied into another conversation does not open. Story 4.2 replaces the single master key with per-conversation
 * data keys; {@code keyVersion} says which key sealed a body.
 */
public interface BodyCipher {

    record Sealed(byte[] bodyEnc, int keyVersion) {}

    Sealed seal(String conversationId, String plaintext);

    /** @throws IllegalStateException when the body was tampered with or sealed by another key */
    String open(String conversationId, byte[] bodyEnc, int keyVersion);
}
