package ma.hdra.messaging.adapter.crypto;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Component;

/**
 * Story 4.2: wraps per-conversation data keys under the master key with AES-256-GCM ({@link AesGcm} layout). The AAD
 * is {@code "hdra-dek|" + conversationId + "|" + version}, with the id in canonical lowercase hex, so a wrapped key
 * copied to another conversation or version does not unwrap.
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

    /** @throws IllegalArgumentException when {@code dek} is not an AES-256 key or the id is not a conversation id */
    WrappedResult wrap(String conversationId, int version, byte[] dek) {
        if (dek == null || dek.length != MasterKeys.KEY_BYTES) {
            throw new IllegalArgumentException("A data key must be " + MasterKeys.KEY_BYTES + " bytes");
        }
        return new WrappedResult(
                AesGcm.seal(keys.current(), aad(conversationId, version), dek, "Data key"), keys.currentKekId());
    }

    /**
     * @throws IllegalStateException when the master key that wrapped it is unknown, or the wrapping was tampered with or
     *     belongs to another conversation or version
     */
    byte[] unwrap(WrappedDataKey stored) {
        var master = keys.byKekId(stored.kekId())
                .orElseThrow(() -> new IllegalStateException("Unknown master key " + stored.kekId()));
        return AesGcm.open(
                master, aad(stored.conversationId(), stored.version()), stored.wrapped(), "Wrapped data key");
    }

    private static byte[] aad(String conversationId, int version) {
        var canonical = new ObjectId(conversationId).toHexString();
        return ("hdra-dek|" + canonical + "|" + version).getBytes(StandardCharsets.UTF_8);
    }
}
