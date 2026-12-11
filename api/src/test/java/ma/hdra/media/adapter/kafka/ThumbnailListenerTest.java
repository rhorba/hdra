package ma.hdra.media.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ma.hdra.media.application.MediaProperties;
import ma.hdra.media.application.MediaStore;
import ma.hdra.media.application.ThumbnailMaker;
import ma.hdra.media.application.ThumbnailService;
import ma.hdra.messaging.MediaProcessing;
import ma.hdra.messaging.MessageStored;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.s3.model.S3Exception;
import tools.jackson.databind.json.JsonMapper;

/** Story 4.1: only IMAGE events with media reach the thumbnail job; its transient errors reach Spring Kafka. */
class ThumbnailListenerTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";

    final JsonMapper json = JsonMapper.builder().build();
    final ThumbnailService thumbnails = mock(ThumbnailService.class);
    final ThumbnailListener listener = new ThumbnailListener(thumbnails, json);

    @Test
    void aTextEventNeverReachesTheJob() {
        listener.onMessageStored(json.writeValueAsString(event("TEXT", null)));

        verifyNoInteractions(thumbnails);
    }

    @Test
    void anImageEventWithoutMediaNeverReachesTheJob() {
        listener.onMessageStored(json.writeValueAsString(event("IMAGE", null)));

        verifyNoInteractions(thumbnails);
    }

    @Test
    void anImageEventIsThumbnailedByItsMediaId() {
        listener.onMessageStored(json.writeValueAsString(event("IMAGE", media())));

        verify(thumbnails).thumbnail(CONVERSATION, 3, MEDIA_ID);
    }

    @Test
    void aTransientErrorEscapesSoKafkaRetries() {
        doThrow(S3Exception.builder().statusCode(503).build()).when(thumbnails).thumbnail(CONVERSATION, 3, MEDIA_ID);

        assertThatThrownBy(() -> listener.onMessageStored(json.writeValueAsString(event("IMAGE", media()))))
                .isInstanceOf(S3Exception.class);
    }

    @Test
    void anErrorInTheImageWorkEndsFailedAndNothingEscapesTheListener() throws Exception {
        var store = mock(MediaStore.class);
        var processing = mock(MediaProcessing.class);
        var maker = mock(ThumbnailMaker.class);
        when(store.get(anyString(), anyLong())).thenReturn(Optional.of(new byte[] {1}));
        when(maker.make(any())).thenThrow(new StackOverflowError());
        var real = new ThumbnailListener(
                new ThumbnailService(
                        store,
                        processing,
                        maker,
                        new MediaProperties(
                                "b",
                                "r",
                                "",
                                "",
                                false,
                                false,
                                5_242_880,
                                List.of("image/png"),
                                Duration.ofMinutes(10))),
                json);

        assertThatCode(() -> real.onMessageStored(json.writeValueAsString(event("IMAGE", media()))))
                .doesNotThrowAnyException();

        verify(processing).thumbnailFailed(CONVERSATION, 3);
        verify(store, never()).put(anyString(), any(), anyString());
    }

    private static MessageStored.Media media() {
        return new MessageStored.Media(MEDIA_ID, "image/png", 2048, 640, 480);
    }

    private static MessageStored event(String type, MessageStored.Media media) {
        return new MessageStored(
                CONVERSATION, 3, "amina", "phone", "c-1", type, new byte[] {1}, 1, Instant.EPOCH, media);
    }
}
