package ma.hdra.receipts.application;

import static ma.hdra.messaging.ReadCursors.Kind.DELIVERED;
import static ma.hdra.messaging.ReadCursors.Kind.READ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import ma.hdra.messaging.ReadCursors;
import ma.hdra.receipts.ReceiptAdvanced;
import org.junit.jupiter.api.Test;

/** Story 2.2: only a cursor that moved becomes a {@link ReceiptAdvanced}; the cursor write is never undone by fan-out. */
class ReceiptServiceTest {

    final List<Object> published = new ArrayList<>();
    final List<String> calls = new ArrayList<>();
    boolean moves = true;

    final ReadCursors cursors = (conversationId, userId, upToSeq, kind) -> {
        calls.add(conversationId + "/" + userId + "/" + upToSeq + "/" + kind);
        return moves;
    };

    @Test
    void aMovedCursorIsPublishedWithTheReportingDevice() {
        var service = new ReceiptService(cursors, published::add);

        service.record("amina", "web-1", "c1", 42, READ);

        assertThat(calls).containsExactly("c1/amina/42/READ");
        assertThat(published).containsExactly(new ReceiptAdvanced("c1", "amina", "web-1", 42, READ));
    }

    @Test
    void aCursorThatDidNotMoveIsNotPublished() {
        moves = false;
        var service = new ReceiptService(cursors, published::add);

        service.record("amina", "web-1", "c1", 42, DELIVERED);

        assertThat(calls).hasSize(1);
        assertThat(published).isEmpty();
    }

    @Test
    void aFailingFanOutDoesNotFailTheRecordedReceipt() {
        var service = new ReceiptService(cursors, event -> {
            throw new IllegalStateException("redis down");
        });

        service.record("amina", "web-1", "c1", 42, DELIVERED);

        assertThat(calls).hasSize(1);
    }

    @Test
    void aStorageFailureReachesTheCaller() {
        ReadCursors broken = (conversationId, userId, upToSeq, kind) -> {
            throw new IllegalStateException("mongo down");
        };
        var service = new ReceiptService(broken, published::add);

        assertThatThrownBy(() -> service.record("amina", "web-1", "c1", 42, DELIVERED))
                .isInstanceOf(IllegalStateException.class);
        assertThat(published).isEmpty();
    }
}
