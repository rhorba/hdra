package ma.hdra.messaging.adapter.crypto;

import static ma.hdra.messaging.adapter.crypto.AesGcmBodyCipherTest.randomKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Arrays;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.junit.jupiter.api.Test;

/** Story 4.2: per-conversation data keys are stored wrapped under the master key, bound to their conversation. */
class KeyWrapperTest {

    final MasterKeys keys = new MasterKeys(randomKey(), "");
    final KeyWrapper wrapper = new KeyWrapper(keys);

    @Test
    void newDataKeysAre32RandomBytes() {
        var first = wrapper.newDataKey();
        var second = wrapper.newDataKey();

        assertThat(first).hasSize(32);
        assertThat(first).isNotEqualTo(second);
    }

    @Test
    void wrapsUnderTheCurrentMasterKeyAndUnwrapsForTheSameConversationAndVersion() {
        var dek = wrapper.newDataKey();

        var wrapped = wrapper.wrap("c1", 2, dek);

        assertThat(wrapped.kekId()).isEqualTo(keys.currentKekId());
        assertThat(wrapped.wrapped()).hasSize(12 + 32 + 16);
        assertThat(wrapper.unwrap(stored("c1", 2, wrapped))).isEqualTo(dek);
    }

    @Test
    void neverRepeatsAWrapping() {
        var dek = wrapper.newDataKey();

        assertThat(wrapper.wrap("c1", 2, dek).wrapped())
                .isNotEqualTo(wrapper.wrap("c1", 2, dek).wrapped());
    }

    @Test
    void aKeyWrappedForOneConversationDoesNotUnwrapForAnother() {
        var wrapped = wrapper.wrap("c1", 2, wrapper.newDataKey());

        assertThatThrownBy(() -> wrapper.unwrap(stored("c2", 2, wrapped))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aKeyWrappedForOneVersionDoesNotUnwrapAsAnother() {
        var wrapped = wrapper.wrap("c1", 2, wrapper.newDataKey());

        assertThatThrownBy(() -> wrapper.unwrap(stored("c1", 3, wrapped))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void rejectsATamperedWrapping() {
        var wrapped = wrapper.wrap("c1", 2, wrapper.newDataKey());
        for (var i : new int[] {0, 12, wrapped.wrapped().length - 1}) {
            var bytes = wrapped.wrapped().clone();
            bytes[i] ^= 1;

            assertThatThrownBy(() -> wrapper.unwrap(new WrappedDataKey("c1", 2, bytes, wrapped.kekId(), Instant.now())))
                    .as("byte %d", i)
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void refusesAWrappingTooShortToHoldAnIvAndATag() {
        for (var bytes : new byte[][] {null, new byte[0], new byte[5], new byte[27]}) {
            assertThatThrownBy(() ->
                            wrapper.unwrap(new WrappedDataKey("c1", 2, bytes, keys.currentKekId(), Instant.now())))
                    .isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void refusesAnUnknownKekId() {
        var wrapped = wrapper.wrap("c1", 2, wrapper.newDataKey());

        assertThatThrownBy(() -> wrapper.unwrap(
                        new WrappedDataKey("c1", 2, wrapped.wrapped(), "0000000000000000", Instant.now())))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void unwrapsUnderThePreviousMasterKeyAfterARotation() {
        var a = randomKey();
        var dek = new KeyWrapper(new MasterKeys(a, "")).newDataKey();
        var wrappedUnderA = new KeyWrapper(new MasterKeys(a, "")).wrap("c1", 2, dek);

        var rotated = new KeyWrapper(new MasterKeys(randomKey(), a));

        assertThat(rotated.unwrap(stored("c1", 2, wrappedUnderA))).isEqualTo(dek);
    }

    @Test
    void cannotUnwrapAfterTheOldMasterKeyIsDropped() {
        var a = randomKey();
        var wrappedUnderA = new KeyWrapper(new MasterKeys(a, "")).wrap("c1", 2, new byte[32]);

        var withoutA = new KeyWrapper(new MasterKeys(randomKey(), ""));

        assertThatThrownBy(() -> withoutA.unwrap(stored("c1", 2, wrappedUnderA)))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void theResultNeverPrintsTheWrappedBytes() {
        var wrapped = wrapper.wrap("c1", 2, wrapper.newDataKey());

        assertThat(wrapped.toString()).contains("60 bytes").doesNotContain(Arrays.toString(wrapped.wrapped()));
        assertThat(wrapped)
                .isEqualTo(new KeyWrapper.WrappedResult(wrapped.wrapped().clone(), wrapped.kekId()));
        assertThat(wrapped.hashCode())
                .isEqualTo(new KeyWrapper.WrappedResult(wrapped.wrapped().clone(), wrapped.kekId()).hashCode());
    }

    private static WrappedDataKey stored(String conversationId, int version, KeyWrapper.WrappedResult wrapped) {
        return new WrappedDataKey(conversationId, version, wrapped.wrapped(), wrapped.kekId(), Instant.now());
    }
}
