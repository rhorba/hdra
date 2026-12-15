package ma.hdra.messaging.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.messaging.domain.MessageType;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class MessageViewTest {

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void neverPrintsItsPlaintextBody() {
        var view = new ConversationController.MessageView(
                4, "amina", "m-4", MessageType.TEXT, "secret words", false, Instant.EPOCH, null, null, false);

        assertThat(view.toString()).doesNotContain("secret words").contains("seq=4");
    }

    @Test
    void anImageViewCarriesItsMediaAndATextViewHasNoMediaKey() {
        var media = new MessageStored.Media("0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60", "image/png", 2048, 640, 480);
        var image = ConversationController.MessageView.of(
                new MessageHistoryService.Entry(5, "amina", "m-5", MessageType.IMAGE, "", false, Instant.EPOCH, media));
        var text = ConversationController.MessageView.of(
                new MessageHistoryService.Entry(4, "amina", "m-4", MessageType.TEXT, "hi", false, Instant.EPOCH, null));

        assertThat(json.readTree(json.writeValueAsString(image)).get("media"))
                .isEqualTo(
                        json.readTree(
                                "{\"id\":\"0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60\",\"mime\":\"image/png\",\"size\":2048,\"w\":640,\"h\":480}"));
        assertThat(json.readTree(json.writeValueAsString(text)).has("media")).isFalse();
        // An unreadable body stays an explicit null, as before.
        var unreadable = ConversationController.MessageView.of(
                new MessageHistoryService.Entry(6, "amina", "m-6", MessageType.TEXT, null, true, Instant.EPOCH, null));
        assertThat(json.readTree(json.writeValueAsString(unreadable)).has("body"))
                .isTrue();
    }

    @Test
    void aDeleteEventShowsItsTargetAndATombstoneShowsDeleted() {
        var event = json.readTree(
                json.writeValueAsString(ConversationController.MessageView.of(new MessageHistoryService.Entry(
                        8, "amina", "delete:5", MessageType.DELETE, null, false, Instant.EPOCH, null, 5L, false))));
        var tombstone = json.readTree(
                json.writeValueAsString(ConversationController.MessageView.of(new MessageHistoryService.Entry(
                        5, "amina", "m-5", MessageType.IMAGE, null, false, Instant.EPOCH, null, null, true))));
        var text = json.readTree(
                json.writeValueAsString(ConversationController.MessageView.of(new MessageHistoryService.Entry(
                        4, "amina", "m-4", MessageType.TEXT, "hi", false, Instant.EPOCH, null))));

        assertThat(event.get("type").asString()).isEqualTo("DELETE");
        assertThat(event.get("targetSeq").asLong()).isEqualTo(5);
        assertThat(event.get("body").isNull()).isTrue();
        assertThat(event.get("unreadable").asBoolean()).isFalse();
        assertThat(event.get("deleted").asBoolean()).isFalse();

        assertThat(tombstone.get("type").asString()).isEqualTo("IMAGE");
        assertThat(tombstone.get("deleted").asBoolean()).isTrue();
        assertThat(tombstone.get("unreadable").asBoolean()).isFalse();
        assertThat(tombstone.get("body").isNull()).isTrue();
        assertThat(tombstone.has("media")).isFalse();
        assertThat(tombstone.has("targetSeq")).isFalse();

        assertThat(text.has("targetSeq")).isFalse();
        assertThat(text.get("deleted").asBoolean()).isFalse();
    }
}
