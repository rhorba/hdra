package ma.hdra.messaging.adapter.crypto;

import java.nio.charset.StandardCharsets;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import ma.hdra.messaging.application.BodyCipher;

/**
 * Key version 1: AES-256-GCM directly under a master key, the scheme before per-conversation data keys (story 4.2).
 * No longer seals new bodies; {@link EnvelopeBodyCipher} delegates version 1 bodies here so they stay readable. The
 * conversation id is the AAD.
 */
class AesGcmBodyCipher implements BodyCipher {

    static final int KEY_VERSION = 1;

    private final SecretKey key;

    AesGcmBodyCipher(String base64Key) {
        this(new SecretKeySpec(MasterKeys.decodeKey(base64Key, "HDRA_MASTER_KEY"), "AES"));
    }

    AesGcmBodyCipher(SecretKey key) {
        this.key = key;
    }

    @Override
    public Sealed seal(String conversationId, String plaintext) {
        return new Sealed(
                AesGcm.seal(key, aad(conversationId), plaintext.getBytes(StandardCharsets.UTF_8), "Body"), KEY_VERSION);
    }

    @Override
    public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
        if (keyVersion != KEY_VERSION) {
            throw new IllegalStateException("Unknown key version " + keyVersion);
        }
        return new String(AesGcm.open(key, aad(conversationId), bodyEnc, "Body"), StandardCharsets.UTF_8);
    }

    static byte[] aad(String conversationId) {
        return conversationId.getBytes(StandardCharsets.UTF_8);
    }
}
