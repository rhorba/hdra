package ma.hdra.messaging.adapter.crypto;

import static ma.hdra.messaging.adapter.crypto.AesGcmBodyCipherTest.randomKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.security.MessageDigest;
import java.util.Base64;
import java.util.HexFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

/** Story 4.2: the master key wraps data keys; a previous one stays readable during rotation. */
class MasterKeysTest {

    @Test
    void theKekIdIsTheFirst8BytesOfTheKeysSha256AsLowercaseHex() throws Exception {
        var key = randomKey();
        var digest =
                MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(key));

        var keys = new MasterKeys(key, "");

        assertThat(keys.currentKekId()).isEqualTo(HexFormat.of().formatHex(digest, 0, 8));
        assertThat(keys.currentKekId()).hasSize(16).matches("[0-9a-f]+");
    }

    @Test
    void findsTheCurrentKeyByItsKekId() {
        var keys = new MasterKeys(randomKey(), "");

        assertThat(keys.byKekId(keys.currentKekId())).contains(keys.current());
    }

    @Test
    void findsThePreviousKeyByItsKekId() {
        var old = randomKey();
        var oldKekId = new MasterKeys(old, "").currentKekId();

        var keys = new MasterKeys(randomKey(), old);

        assertThat(keys.byKekId(oldKekId)).isPresent();
        assertThat(keys.byKekId(oldKekId)).isNotEqualTo(keys.byKekId(keys.currentKekId()));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"   "})
    void aBlankPreviousKeyMeansNone(String previous) {
        var keys = new MasterKeys(randomKey(), previous);

        assertThat(keys.byKekId("0000000000000000")).isEmpty();
        assertThat(keys.byKekId(null)).isEmpty();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"not base64!", "c2hvcnQ="})
    void failsFastWithoutAValidCurrentKey(String key) {
        assertThatThrownBy(() -> new MasterKeys(key, ""))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HDRA_MASTER_KEY")
                .satisfies(e -> {
                    if (key != null && !key.isEmpty()) {
                        assertThat(e.getMessage()).doesNotContain(key);
                    }
                });
    }

    @ParameterizedTest
    @ValueSource(strings = {"not base64!", "c2hvcnQ="})
    void failsFastWithAnInvalidPreviousKey(String previous) {
        assertThatThrownBy(() -> new MasterKeys(randomKey(), previous))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HDRA_MASTER_KEY_PREVIOUS")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(previous));
    }

    @Test
    void failsFastWhenThePreviousKeyIsTheCurrentOne() {
        var key = randomKey();

        assertThatThrownBy(() -> new MasterKeys(key, " " + key + " "))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("HDRA_MASTER_KEY_PREVIOUS")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(key));
    }

    @Test
    void neverPrintsKeyMaterial() {
        var key = randomKey();

        assertThat(new MasterKeys(key, "").toString()).doesNotContain(key);
    }
}
