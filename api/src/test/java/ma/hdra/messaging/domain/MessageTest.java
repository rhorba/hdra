package ma.hdra.messaging.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.MessageStored;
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
    void aTextMessageHasNoMedia() {
        assertThat(message(new byte[] {1}).media()).isNull();
    }

    @Test
    void imageMessagesCompareTheirMediaAndPrintItsIdsOnly() {
        var media = new MessageMedia("media/c/abc", "image/png", 2048, 640, 480, null, MessageMedia.Status.PENDING);
        var image = new Message("c", 1, "u", "d", "m", MessageType.IMAGE, new byte[] {1}, 1, Instant.EPOCH, media);
        var same = new Message(
                "c",
                1,
                "u",
                "d",
                "m",
                MessageType.IMAGE,
                new byte[] {1},
                1,
                Instant.EPOCH,
                new MessageMedia("media/c/abc", "image/png", 2048, 640, 480, null, MessageMedia.Status.PENDING));
        var ready = new Message(
                "c",
                1,
                "u",
                "d",
                "m",
                MessageType.IMAGE,
                new byte[] {1},
                1,
                Instant.EPOCH,
                new MessageMedia("media/c/abc", "image/png", 2048, 640, 480, null, MessageMedia.Status.READY));

        assertThat(image).isEqualTo(same).hasSameHashCodeAs(same).isNotEqualTo(ready);
        assertThat(image).isNotEqualTo(message(new byte[] {1}));
        assertThat(image.toString()).contains("media=").contains("1 bytes");
    }

    @Test
    void theMediaIdIsTheLastSegmentOfTheKey() {
        var media = new MessageMedia(
                "media/65a1b2c3d4e5f6a7b8c9d0e1/0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60",
                "image/jpeg",
                1,
                1,
                1,
                null,
                MessageMedia.Status.PENDING);

        assertThat(media.mediaId()).isEqualTo("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60");
    }

    @Test
    void theWireShapeCarriesTheMediaIdNeverTheKey() {
        var media = new MessageMedia(
                "media/65a1b2c3d4e5f6a7b8c9d0e1/0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60",
                "image/png",
                2048,
                640,
                480,
                "thumbs/x",
                MessageMedia.Status.READY);

        assertThat(media.toWire())
                .isEqualTo(
                        new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/png", 2048, 640, 480));
        assertThat(media.toWire().toString()).doesNotContain("media/");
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
