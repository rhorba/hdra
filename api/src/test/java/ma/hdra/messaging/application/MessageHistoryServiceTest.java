package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.MessageHistoryService.Entry;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageMedia;
import ma.hdra.messaging.domain.MessageType;
import org.junit.jupiter.api.Test;

class MessageHistoryServiceTest {

    @Test
    void anEntryNeverPrintsItsPlaintextBody() {
        var entry = new Entry(4, "amina", "m-4", MessageType.TEXT, "secret words", false, Instant.EPOCH, null);

        assertThat(entry.toString())
                .doesNotContain("secret words")
                .contains("seq=4")
                .contains("body=12 chars");
    }

    @Test
    void anUnreadableEntryPrintsWithoutABody() {
        var entry = new Entry(4, "amina", "m-4", MessageType.TEXT, null, true, Instant.EPOCH, null);

        assertThat(entry.toString()).contains("unreadable");
    }

    final BodyCipher cipher = new BodyCipher() {
        @Override
        public Sealed seal(String conversationId, String plaintext) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
            return bodyEnc.length == 0 ? "" : "salam";
        }
    };

    @Test
    void anImageEntryCarriesItsMediaByIdNeverByKey() {
        var key = "media/65a1b2c3d4e5f6a7b8c9d0e1/0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";
        var image = new Message(
                "65a1b2c3d4e5f6a7b8c9d0e1",
                5,
                "amina",
                "phone",
                "m-5",
                MessageType.IMAGE,
                new byte[0],
                1,
                Instant.EPOCH,
                new MessageMedia(key, "image/webp", 99, 10, 20, null, MessageMedia.Status.PENDING));

        var entry = MessageHistoryService.read(cipher, image);

        assertThat(entry.type()).isEqualTo(MessageType.IMAGE);
        assertThat(entry.body()).isEmpty();
        assertThat(entry.media())
                .isEqualTo(new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/webp", 99, 10, 20));
    }

    @Test
    void aTextEntryHasNoMedia() {
        var text = new Message(
                "65a1b2c3d4e5f6a7b8c9d0e1",
                5,
                "amina",
                "phone",
                "m-5",
                MessageType.TEXT,
                new byte[1],
                1,
                Instant.EPOCH);

        assertThat(MessageHistoryService.read(cipher, text).media()).isNull();
    }

    /** Story 4.4, until batch 2 gives them their own shape: no body to open, so the cipher is never asked. */
    @Test
    void aDeleteEventAndATombstonePassThroughWithoutABody() {
        BodyCipher refusing = new BodyCipher() {
            @Override
            public Sealed seal(String conversationId, String plaintext) {
                throw new UnsupportedOperationException();
            }

            @Override
            public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
                throw new AssertionError("no body to open");
            }
        };
        var event = new Message(
                "65a1b2c3d4e5f6a7b8c9d0e1",
                6,
                "amina",
                null,
                "delete:5",
                MessageType.DELETE,
                new byte[0],
                0,
                Instant.EPOCH,
                null,
                5L,
                null);
        var tombstone = new Message(
                "65a1b2c3d4e5f6a7b8c9d0e1",
                5,
                "amina",
                "phone",
                "m-5",
                MessageType.TEXT,
                new byte[0],
                0,
                Instant.EPOCH,
                null,
                null,
                Instant.EPOCH.plusSeconds(60));

        for (var message : java.util.List.of(event, tombstone)) {
            var entry = MessageHistoryService.read(refusing, message);
            assertThat(entry.seq()).isEqualTo(message.seq());
            assertThat(entry.type()).isEqualTo(message.type());
            assertThat(entry.body()).isNull();
            assertThat(entry.unreadable()).isTrue();
            assertThat(entry.media()).isNull();
        }
    }
}
