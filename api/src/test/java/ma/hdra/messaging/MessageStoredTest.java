package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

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

    @Test
    void comparesTheMediaToo() {
        var media = new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/png", 2048, 640, 480);
        var image = new MessageStored("c-1", 3, "amina", "phone", "m-3", "IMAGE", body, 1, Instant.EPOCH, media);
        var same = new MessageStored(
                "c-1",
                3,
                "amina",
                "phone",
                "m-3",
                "IMAGE",
                body.clone(),
                1,
                Instant.EPOCH,
                new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/png", 2048, 640, 480));

        assertThat(image).isEqualTo(same).hasSameHashCodeAs(same).isNotEqualTo(event);
        assertThat(event.media()).isNull();
    }

    @Test
    void readsAnEventPublishedBeforeMediaExistedWithNoMedia() {
        // An event already on the topic (or in flight on Redis) during a rolling deploy has no media field.
        var old = "{\"conversationId\":\"c-1\",\"seq\":3,\"senderId\":\"amina\",\"senderDeviceId\":\"phone\","
                + "\"clientMsgId\":\"m-3\",\"messageType\":\"TEXT\",\"bodyEnc\":\"KhFjBQ==\",\"keyVersion\":1,"
                + "\"createdAt\":\"1970-01-01T00:00:00Z\"}";

        var read = JsonMapper.builder().build().readValue(old, MessageStored.class);

        assertThat(read).isEqualTo(event);
        assertThat(read.media()).isNull();
    }

    @Test
    void anImageEventRoundTripsThroughJson() {
        var json = JsonMapper.builder().build();
        var image = new MessageStored(
                "c-1",
                3,
                "amina",
                "phone",
                "m-3",
                "IMAGE",
                body,
                1,
                Instant.EPOCH,
                new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/webp", 10, 1, 2));

        assertThat(json.readValue(json.writeValueAsString(image), MessageStored.class))
                .isEqualTo(image);
    }

    // --- story 4.4: the DELETE event
    // ----------------------------------------------------------------------------------

    final MessageStored deleteEvent =
            new MessageStored("c-1", 8, "amina", null, "delete:3", "DELETE", null, 0, Instant.EPOCH, null, 3L);

    @Test
    void aDeleteEventCarriesItsTargetAndNoBody() {
        assertThat(deleteEvent.targetSeq()).isEqualTo(3L);
        assertThat(deleteEvent.bodyEnc()).isNull();
        assertThat(deleteEvent.toString()).contains("targetSeq=3").contains("bodyEnc=0 bytes");
        assertThat(event.targetSeq()).isNull();
        assertThat(event.toString()).doesNotContain("targetSeq");
    }

    @Test
    void comparesTheTargetSeqToo() {
        var same = new MessageStored("c-1", 8, "amina", null, "delete:3", "DELETE", null, 0, Instant.EPOCH, null, 3L);
        var other = new MessageStored("c-1", 8, "amina", null, "delete:3", "DELETE", null, 0, Instant.EPOCH, null, 4L);

        assertThat(deleteEvent).isEqualTo(same).hasSameHashCodeAs(same).isNotEqualTo(other);
    }

    @Test
    void aDeleteEventRoundTripsThroughJson() {
        var json = JsonMapper.builder().build();

        assertThat(json.readValue(json.writeValueAsString(deleteEvent), MessageStored.class))
                .isEqualTo(deleteEvent);
    }

    @Test
    void readsAnEventPublishedBefore44WithNoTargetSeq() {
        // In flight on the topic or on Redis during a rolling deploy: media and targetSeq both absent.
        var old = "{\"conversationId\":\"c-1\",\"seq\":3,\"senderId\":\"amina\",\"senderDeviceId\":\"phone\","
                + "\"clientMsgId\":\"m-3\",\"messageType\":\"TEXT\",\"bodyEnc\":\"KhFjBQ==\",\"keyVersion\":1,"
                + "\"createdAt\":\"1970-01-01T00:00:00Z\",\"media\":null}";

        var read = JsonMapper.builder().build().readValue(old, MessageStored.class);

        assertThat(read).isEqualTo(event);
        assertThat(read.targetSeq()).isNull();
    }

    // --- story 6.6: the recipients
    // ----------------------------------------------------------------------------------

    @Test
    void theRecipientsRoundTripAreComparedAndCanBeDropped() {
        var json = JsonMapper.builder().build();
        var named = new MessageStored(
                "c-1",
                3,
                "amina",
                "phone",
                "m-3",
                "TEXT",
                body,
                1,
                Instant.EPOCH,
                null,
                null,
                List.of("amina", "youssef"));

        assertThat(json.readValue(json.writeValueAsString(named), MessageStored.class))
                .isEqualTo(named)
                .hasSameHashCodeAs(named);
        assertThat(named).isNotEqualTo(event);
        assertThat(named.withoutRecipients()).isEqualTo(event);
    }

    @Test
    void readsAnEventPublishedBefore66WithNoRecipients() {
        var old = "{\"conversationId\":\"c-1\",\"seq\":3,\"senderId\":\"amina\",\"senderDeviceId\":\"phone\","
                + "\"clientMsgId\":\"m-3\",\"messageType\":\"TEXT\",\"bodyEnc\":\"KhFjBQ==\",\"keyVersion\":1,"
                + "\"createdAt\":\"1970-01-01T00:00:00Z\",\"media\":null,\"targetSeq\":null}";

        var read = JsonMapper.builder().build().readValue(old, MessageStored.class);

        assertThat(read).isEqualTo(event);
        assertThat(read.recipients()).isNull();
    }
}
