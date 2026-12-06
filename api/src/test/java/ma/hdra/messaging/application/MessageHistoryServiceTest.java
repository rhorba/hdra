package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import ma.hdra.messaging.application.MessageHistoryService.Entry;
import ma.hdra.messaging.domain.MessageType;
import org.junit.jupiter.api.Test;

class MessageHistoryServiceTest {

    @Test
    void anEntryNeverPrintsItsPlaintextBody() {
        var entry = new Entry(4, "amina", "m-4", MessageType.TEXT, "secret words", false, Instant.EPOCH);

        assertThat(entry.toString())
                .doesNotContain("secret words")
                .contains("seq=4")
                .contains("body=12 chars");
    }

    @Test
    void anUnreadableEntryPrintsWithoutABody() {
        var entry = new Entry(4, "amina", "m-4", MessageType.TEXT, null, true, Instant.EPOCH);

        assertThat(entry.toString()).contains("unreadable");
    }
}
