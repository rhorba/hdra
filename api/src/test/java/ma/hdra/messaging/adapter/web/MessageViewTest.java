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
                4, "amina", "m-4", MessageType.TEXT, "secret words", false, Instant.EPOCH, null);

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
}
