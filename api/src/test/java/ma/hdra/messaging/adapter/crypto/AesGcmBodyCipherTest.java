package ma.hdra.messaging.adapter.crypto;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Database doc §3.4: bodies are stored encrypted; interim single master key until story 4.2. */
class AesGcmBodyCipherTest {

    static String randomKey() {
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        return Base64.getEncoder().encodeToString(key);
    }

    final AesGcmBodyCipher cipher = new AesGcmBodyCipher(randomKey());

    @Test
    void roundTripsText() {
        var sealed = cipher.seal("c-1", "سلام، labas? 👋");

        assertThat(sealed.keyVersion()).isEqualTo(1);
        assertThat(cipher.open("c-1", sealed.bodyEnc(), sealed.keyVersion())).isEqualTo("سلام، labas? 👋");
    }

    @Test
    void neverStoresThePlaintextAndNeverRepeatsACiphertext() {
        var first = cipher.seal("c-1", "hello hello hello");
        var second = cipher.seal("c-1", "hello hello hello");

        assertThat(new String(first.bodyEnc(), StandardCharsets.ISO_8859_1)).doesNotContain("hello");
        assertThat(first.bodyEnc()).isNotEqualTo(second.bodyEnc());
    }

    @Test
    void rejectsATamperedCiphertext() {
        var body = cipher.seal("c-1", "pay 10").bodyEnc();
        body[body.length - 1] ^= 1;

        assertThatThrownBy(() -> cipher.open("c-1", body, 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesABodyTooShortToHoldAnIvAndATag() {
        for (var body : new byte[][] {null, new byte[0], new byte[5], new byte[27]}) {
            assertThatThrownBy(() -> cipher.open("c-1", body, 1)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aCiphertextMovedToAnotherConversationDoesNotOpen() {
        var body = cipher.seal("c-1", "for c-1 only").bodyEnc();

        assertThatThrownBy(() -> cipher.open("c-2", body, 1)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anotherKeyCannotOpenIt() {
        var body = cipher.seal("c-1", "secret").bodyEnc();

        assertThatThrownBy(() -> new AesGcmBodyCipher(randomKey()).open("c-1", body, 1))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refusesAnUnknownKeyVersion() {
        var body = cipher.seal("c-1", "x").bodyEnc();

        assertThatThrownBy(() -> cipher.open("c-1", body, 2)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not base64!", "c2hvcnQ="})
    void failsFastWithoutAValid32ByteKey(String key) {
        assertThatThrownBy(() -> new AesGcmBodyCipher(key))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HDRA_MASTER_KEY")
                // The configured value is never echoed (an empty one trivially is not).
                .satisfies(e -> {
                    if (key != null && !key.isEmpty()) {
                        assertThat(e.getMessage()).doesNotContain(key);
                    }
                });
    }
}
