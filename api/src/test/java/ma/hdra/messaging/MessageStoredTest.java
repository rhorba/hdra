package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

class MessageStoredTest {

    final byte[] body = {42, 17, 99, 5};
    final MessageStored event = new MessageStored("c-1", 3, "amina", "phone", "m-3", "TEXT", body, 1, Instant.EPOCH);

    @Test
    void printsTheCiphertextByLengthOnly() {
        assertThat(event.toString()).contains("bodyEnc=4 bytes").doesNotContain(Arrays.toString(body));
    }

    @Test
    void comparesTheCiphertextByContent() {
        var same = new MessageStored("c-1", 3, "amina", "phone", "m-3", "TEXT", body.clone(), 1, Instant.EPOCH);
        var other = new MessageStored("c-1", 3, "amina", "phone", "m-3", "TEXT", new byte[] {1}, 1, Instant.EPOCH);

        assertThat(event).isEqualTo(same).hasSameHashCodeAs(same).isNotEqualTo(other);
    }
}
