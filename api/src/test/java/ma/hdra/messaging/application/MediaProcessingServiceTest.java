package ma.hdra.messaging.application;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/** Story 4.1: the thumbnail job settles an image's status once; anything malformed changes nothing. */
class MediaProcessingServiceTest {

    static final String CONVERSATION = new ObjectId().toHexString();

    final MessageRepository messages = mock(MessageRepository.class);
    final MediaProcessingService service = new MediaProcessingService(messages);

    @Test
    void aReadyThumbnailIsRecordedWithTheMeasuredSize() {
        service.thumbnailReady(CONVERSATION, 7, 4000, 3000, "media/c/m-thumb");

        verify(messages).completeMedia(CONVERSATION, 7, 4000, 3000, "media/c/m-thumb");
    }

    @Test
    void aFailureIsRecorded() {
        service.thumbnailFailed(CONVERSATION, 7);

        verify(messages).failMedia(CONVERSATION, 7);
    }

    @Test
    void aSecondReportIsANoOpWithoutError() {
        when(messages.completeMedia(CONVERSATION, 7, 1, 1, "k")).thenReturn(false);
        when(messages.failMedia(CONVERSATION, 7)).thenReturn(false);

        service.thumbnailReady(CONVERSATION, 7, 1, 1, "k");
        service.thumbnailFailed(CONVERSATION, 7);

        verify(messages).completeMedia(CONVERSATION, 7, 1, 1, "k");
        verify(messages).failMedia(CONVERSATION, 7);
    }

    @Test
    void malformedReportsNeverReachTheRepository() {
        service.thumbnailReady("not-an-id", 7, 1, 1, "k");
        service.thumbnailReady(null, 7, 1, 1, "k");
        service.thumbnailReady(CONVERSATION, 0, 1, 1, "k");
        service.thumbnailReady(CONVERSATION, 7, 0, 1, "k");
        service.thumbnailReady(CONVERSATION, 7, 1, 0, "k");
        service.thumbnailReady(CONVERSATION, 7, 1, 1, null);
        service.thumbnailReady(CONVERSATION, 7, 1, 1, " ");
        service.thumbnailFailed("not-an-id", 7);
        service.thumbnailFailed(CONVERSATION, -1);

        verifyNoInteractions(messages);
    }
}
