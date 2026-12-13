package ma.hdra.messaging.adapter.crypto;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.springframework.stereotype.Component;

/**
 * Story 4.2: wraps per-conversation data keys under the master key with AES-256-GCM. Layout: 12-byte random IV, then
 * ciphertext and 16-byte tag. The AAD is {@code "hdra-dek|" + conversationId + "|" + version}, so a wrapped key copied
 * to another conversation or version does not unwrap.
 */
@Component
class KeyWrapper {

    /** Compares the wrapped key by content; {@code toString} shows only its length. */
    record WrappedResult(byte[] wrapped, String kekId) {

        @Override
        public boolean equals(Object other) {
            return other instanceof WrappedResult that
                    && kekId.equals(that.kekId)
                    && Arrays.equals(wrapped, that.wrapped);
        }

        @Override
        public int hashCode() {
            return 31 * Arrays.hashCode(wrapped) + kekId.hashCode();
        }

        @Override
        public String toString() {
            return "WrappedResult[wrapped=" + wrapped.length + " bytes, kekId=" + kekId + "]";
        }
    }

    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;
    private static final String TRANSFORMATION = "AES/GCM/NoPadding";

    private final MasterKeys keys;
    private final SecureRandom random = new SecureRandom();

    KeyWrapper(MasterKeys keys) {
        this.keys = keys;
    }

    /** A fresh AES-256 data key. */
    byte[] newDataKey() {
        var dek = new byte[MasterKeys.KEY_BYTES];
        random.nextBytes(dek);
        return dek;
    }

    WrappedResult wrap(String conversationId, int version, byte[] dek) {
        var iv = new byte[IV_BYTES];
        random.nextBytes(iv);
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.ENCRYPT_MODE, keys.current(), new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(conversationId, version));
            var sealed = cipher.doFinal(dek);
            return new WrappedResult(
                    ByteBuffer.allocate(IV_BYTES + sealed.length)
                            .put(iv)
                            .put(sealed)
                            .array(),
                    keys.currentKekId());
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Data key wrapping failed", e);
        }
    }

    /**
     * @throws IllegalStateException when the master key that wrapped it is unknown, or the wrapping was tampered with or
     *     belongs to another conversation or version
     */
    byte[] unwrap(WrappedDataKey stored) {
        var master = keys.byKekId(stored.kekId())
                .orElseThrow(() -> new IllegalStateException("Unknown master key " + stored.kekId()));
        var wrapped = stored.wrapped();
        // Shorter than IV + tag cannot be a wrapping, and would make the JCE throw IllegalArgumentException.
        if (wrapped == null || wrapped.length < IV_BYTES + TAG_BITS / 8) {
            throw new IllegalStateException("Wrapped data key is too short");
        }
        try {
            var cipher = Cipher.getInstance(TRANSFORMATION);
            cipher.init(Cipher.DECRYPT_MODE, master, new GCMParameterSpec(TAG_BITS, wrapped, 0, IV_BYTES));
            cipher.updateAAD(aad(stored.conversationId(), stored.version()));
            return cipher.doFinal(wrapped, IV_BYTES, wrapped.length - IV_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("Data key could not be unwrapped", e);
        }
    }

    private static byte[] aad(String conversationId, int version) {
        return ("hdra-dek|" + conversationId + "|" + version).getBytes(StandardCharsets.UTF_8);
    }
}
