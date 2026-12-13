package ma.hdra.messaging.adapter.crypto;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Optional;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Story 4.2: the master keys that wrap per-conversation data keys. New wrappings use the current key
 * ({@code HDRA_MASTER_KEY}); during a rotation the previous one ({@code HDRA_MASTER_KEY_PREVIOUS}) still unwraps what
 * it wrapped. A wrapping names its key by kekId: the first 8 bytes of the key's SHA-256, as lowercase hex. Neither the
 * keys nor their configured values are ever printed.
 */
@Component
class MasterKeys {

    static final int KEY_BYTES = 32;
    private static final int KEK_ID_BYTES = 8;

    private final SecretKey current;
    private final String currentKekId;
    private final SecretKey previous;
    private final String previousKekId;

    MasterKeys(
            @Value("${hdra.crypto.master-key:}") String base64Current,
            @Value("${hdra.crypto.master-key-previous:}") String base64Previous) {
        var currentBytes = decodeKey(base64Current, "HDRA_MASTER_KEY");
        this.current = new SecretKeySpec(currentBytes, "AES");
        this.currentKekId = kekId(currentBytes);
        if (base64Previous == null || base64Previous.isBlank()) {
            this.previous = null;
            this.previousKekId = null;
        } else {
            var previousBytes = decodeKey(base64Previous, "HDRA_MASTER_KEY_PREVIOUS");
            if (Arrays.equals(previousBytes, currentBytes)) {
                throw new IllegalStateException(
                        "HDRA_MASTER_KEY_PREVIOUS must differ from HDRA_MASTER_KEY (leave it empty when not rotating)");
            }
            this.previous = new SecretKeySpec(previousBytes, "AES");
            this.previousKekId = kekId(previousBytes);
        }
    }

    SecretKey current() {
        return current;
    }

    String currentKekId() {
        return currentKekId;
    }

    /** The kekId of the key being rotated out; empty when no rotation is in progress. */
    Optional<String> previousKekId() {
        return Optional.ofNullable(previousKekId);
    }

    /** The current or previous key with this kekId; empty for any other (a key that was rotated out). */
    Optional<SecretKey> byKekId(String kekId) {
        if (currentKekId.equals(kekId)) {
            return Optional.of(current);
        }
        if (previousKekId != null && previousKekId.equals(kekId)) {
            return Optional.of(previous);
        }
        return Optional.empty();
    }

    @Override
    public String toString() {
        return "MasterKeys[current=" + currentKekId + ", previous=" + previousKekId + "]";
    }

    /** Fails startup without a usable key; the message never echoes the configured value. */
    static byte[] decodeKey(String base64Key, String name) {
        byte[] bytes;
        try {
            bytes = base64Key == null ? new byte[0] : Base64.getDecoder().decode(base64Key.trim());
        } catch (IllegalArgumentException e) {
            bytes = new byte[0];
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalStateException(
                    name + " must be 32 random bytes, base64-encoded (generate: openssl rand -base64 32)");
        }
        return bytes;
    }

    private static String kekId(byte[] key) {
        try {
            var digest = MessageDigest.getInstance("SHA-256").digest(key);
            return HexFormat.of().formatHex(digest, 0, KEK_ID_BYTES);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is not available", e);
        }
    }
}
