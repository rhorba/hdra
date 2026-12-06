package ma.hdra.messaging.adapter.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import ma.hdra.messaging.application.BodyCipher;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * AES-256-GCM under {@code HDRA_MASTER_KEY} (key version 1): the interim scheme until per-conversation envelope keys
 * in story 4.2. Layout: 12-byte random IV, then ciphertext and 16-byte tag. The conversation id is the AAD.
 */
@Component
class AesGcmBodyCipher implements BodyCipher {

    static final int KEY_VERSION = 1;
    private static final int KEY_BYTES = 32;
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final SecretKey key;
    private final SecureRandom random = new SecureRandom();

    AesGcmBodyCipher(@Value("${hdra.crypto.master-key:}") String base64Key) {
        this.key = new SecretKeySpec(decodeKey(base64Key), "AES");
    }

    @Override
    public Sealed seal(String conversationId, String plaintext) {
        var iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(conversationId.getBytes(StandardCharsets.UTF_8));
            var sealed = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            return new Sealed(
                    ByteBuffer.allocate(IV_BYTES + sealed.length)
                            .put(iv)
                            .put(sealed)
                            .array(),
                    KEY_VERSION);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Body encryption failed", e);
        }
    }

    @Override
    public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
        if (keyVersion != KEY_VERSION) {
            throw new IllegalStateException("Unknown key version " + keyVersion);
        }
        // Shorter than IV + tag cannot be a sealed body, and would make the JCE throw IllegalArgumentException.
        if (bodyEnc == null || bodyEnc.length < IV_BYTES + TAG_BITS / 8) {
            throw new IllegalStateException("Body is too short to be sealed");
        }
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BITS, bodyEnc, 0, IV_BYTES));
            cipher.updateAAD(conversationId.getBytes(StandardCharsets.UTF_8));
            return new String(cipher.doFinal(bodyEnc, IV_BYTES, bodyEnc.length - IV_BYTES), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Body could not be decrypted", e);
        }
    }

    /** Fails startup without a usable key; the message never echoes the configured value. */
    private static byte[] decodeKey(String base64Key) {
        byte[] bytes;
        try {
            bytes = base64Key == null ? new byte[0] : Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            bytes = new byte[0];
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                    "HDRA_MASTER_KEY must be 32 random bytes, base64-encoded (generate: openssl rand -base64 32)");
        }
        return bytes;
    }
}
