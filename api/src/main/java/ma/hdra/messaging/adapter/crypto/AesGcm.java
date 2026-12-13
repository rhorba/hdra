package ma.hdra.messaging.adapter.crypto;

import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import javax.crypto.Cipher;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * The AES-256-GCM primitive behind message bodies (every key version) and data key wrapping. Layout: 12-byte random
 * IV, then ciphertext and 16-byte tag. Failures name only {@code what} was being sealed, never the bytes involved.
 */
final class AesGcm {

    static final int IV_BYTES = 12;
    static final int TAG_BYTES = 16;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";
    private static final SecureRandom RANDOM = new SecureRandom();

    private AesGcm() {}

    static byte[] seal(SecretKey key, byte[] aad, byte[] plaintext, String what) {
        var iv = new byte[IV_BYTES];
        RANDOM.nextBytes(iv);
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * 8, iv));
            cipher.updateAAD(aad);
            var sealed = cipher.doFinal(plaintext);
            return ByteBuffer.allocate(IV_BYTES + sealed.length)
                    .put(iv)
                    .put(sealed)
                    .array();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(what + " encryption failed", e);
        }
    }

    /** @throws IllegalStateException when {@code sealed} is too short, tampered with, or sealed by another key or AAD */
    static byte[] open(SecretKey key, byte[] aad, byte[] sealed, String what) {
        // Shorter than IV + tag cannot be sealed, and would make the JCE throw IllegalArgumentException.
        if (sealed == null || sealed.length < IV_BYTES + TAG_BYTES) {
            throw new IllegalStateException(what + " is too short to be sealed");
        }
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, key, new GCMParameterSpec(TAG_BYTES * 8, sealed, 0, IV_BYTES));
            cipher.updateAAD(aad);
            return cipher.doFinal(sealed, IV_BYTES, sealed.length - IV_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(what + " could not be decrypted", e);
        }
    }
}
