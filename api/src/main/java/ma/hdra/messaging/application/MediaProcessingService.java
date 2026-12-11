package ma.hdra.messaging.application;

import ma.hdra.messaging.MediaProcessing;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

@Service
class MediaProcessingService implements MediaProcessing {

    private final MessageRepository messages;

    MediaProcessingService(MessageRepository messages) {
        this.messages = messages;
    }

    @Override
    public void thumbnailReady(String conversationId, long seq, int w, int h, String thumbKey) {
        // M008 requires w, h >= 1 and a string thumbKey; anything else would fail the validator, so it is dropped here.
        if (!valid(conversationId, seq) || w < 1 || h < 1 || thumbKey == null || thumbKey.isBlank()) {
            return;
        }
        messages.completeMedia(conversationId, seq, w, h, thumbKey);
    }

    @Override
    public void thumbnailFailed(String conversationId, long seq) {
        if (!valid(conversationId, seq)) {
            return;
        }
        messages.failMedia(conversationId, seq);
    }

    private static boolean valid(String conversationId, long seq) {
        return conversationId != null && ObjectId.isValid(conversationId) && seq >= 1;
    }
}
