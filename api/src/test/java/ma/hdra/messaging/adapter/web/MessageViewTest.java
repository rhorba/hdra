package ma.hdra.messaging.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.domain.MessageType;
import org.junit.jupiter.api.Test;

class MessageViewTest {

    @Test
    void neverPrintsItsPlaintextBody() {
        var view = new ConversationController.MessageView(
                4, "amina", "m-4", MessageType.TEXT, "secret words", false, Instant.EPOCH);

        assertThat(view.toString()).doesNotContain("secret words").contains("seq=4");
    }
}
