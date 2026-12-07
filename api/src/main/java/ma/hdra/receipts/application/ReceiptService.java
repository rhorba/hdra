package ma.hdra.receipts.application;

import ma.hdra.messaging.ReadCursors;
import ma.hdra.receipts.ReceiptAdvanced;
import ma.hdra.receipts.ReceiptRecorder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

@Service
class ReceiptService implements ReceiptRecorder {

    private static final Logger log = LoggerFactory.getLogger(ReceiptService.class);

    private final ReadCursors cursors;
    private final ApplicationEventPublisher events;

    ReceiptService(ReadCursors cursors, ApplicationEventPublisher events) {
        this.cursors = cursors;
        this.events = events;
    }

    @Override
    public void record(String userId, String deviceId, String conversationId, long upToSeq, ReadCursors.Kind kind) {
        if (!cursors.advance(conversationId, userId, upToSeq, kind)) {
            return;
        }
        try {
            events.publishEvent(new ReceiptAdvanced(conversationId, userId, deviceId, upToSeq, kind));
        } catch (RuntimeException e) {
            // The cursor is stored; a missed push is repaired by the client's sync.
            log.warn("receipt fan-out failed: {}", e.getClass().getSimpleName());
        }
    }
}
