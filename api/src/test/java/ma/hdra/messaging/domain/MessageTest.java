package ma.hdra.messaging.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.application.BodyCipher.Sealed;
import org.junit.jupiter.api.Test;

/** Records holding ciphertext compare it by content and never print it. */
class MessageTest {

    static Message message(byte[] body) {
        return new Message("c", 1, "u", "d", "m", MessageType.TEXT, body, 1, Instant.EPOCH);
    }

    @Test
    void messagesCompareCiphertextByContent() {
        assertThat(message(new byte[] {1, 2}))
                .isEqualTo(message(new byte[] {1, 2}))
                .hasSameHashCodeAs(message(new byte[] {1, 2}));
        assertThat(message(new byte[] {1, 2})).isNotEqualTo(message(new byte[] {1, 3}));
        assertThat(message(new byte[] {1, 2}).toString()).contains("2 bytes").doesNotContain("[B@");
    }

    @Test
    void sealedComparesCiphertextByContent() {
        assertThat(new Sealed(new byte[] {7}, 1))
                .isEqualTo(new Sealed(new byte[] {7}, 1))
                .hasSameHashCodeAs(new Sealed(new byte[] {7}, 1));
        assertThat(new Sealed(new byte[] {7}, 1)).isNotEqualTo(new Sealed(new byte[] {7}, 2));
        assertThat(new Sealed(new byte[] {7}, 1).toString()).contains("1 bytes");
    }
}
