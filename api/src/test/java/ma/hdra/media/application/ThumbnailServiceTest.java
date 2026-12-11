package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Optional;
import javax.imageio.ImageIO;
import ma.hdra.messaging.MediaProcessing;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import software.amazon.awssdk.services.s3.model.S3Exception;

/**
 * Story 4.1: one IMAGE event becomes a thumbnail and READY, or FAILED for anything permanent; only a transient store
 * error escapes, so Spring Kafka retries it.
 */
class ThumbnailServiceTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";
    static final String KEY = "media/" + CONVERSATION + "/" + MEDIA_ID;
    static final String THUMB_KEY = KEY + "-thumb";

    final MediaStore store = mock(MediaStore.class);
    final MediaProcessing processing = mock(MediaProcessing.class);
    final ThumbnailService service =
            new ThumbnailService(store, processing, new ThumbnailMaker(), MediaTestProperties.DEFAULTS);

    @Test
    void aValidImageGetsAJpegThumbnailThenReadyWithItsRealSize() throws Exception {
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.of(png(1600, 1200)));

        service.thumbnail(CONVERSATION, 7, MEDIA_ID);

        var bytes = ArgumentCaptor.forClass(byte[].class);
        var order = inOrder(store, processing);
        order.verify(store).put(eq(THUMB_KEY), bytes.capture(), eq("image/jpeg"));
        order.verify(processing).thumbnailReady(CONVERSATION, 7, 1600, 1200, THUMB_KEY);
        var thumb = ImageIO.read(new ByteArrayInputStream(bytes.getValue()));
        assertThat(thumb.getWidth()).isEqualTo(320);
        assertThat(thumb.getHeight()).isEqualTo(240);
    }

    @Test
    void aMissingObjectFailsAndNothingIsWritten() {
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.empty());

        service.thumbnail(CONVERSATION, 7, MEDIA_ID);

        verify(processing).thumbnailFailed(CONVERSATION, 7);
        verify(store, never()).put(anyString(), any(), anyString());
        verify(processing, never()).thumbnailReady(anyString(), anyLong(), any(int.class), any(int.class), any());
    }

    @Test
    void anObjectOverTheLimitFailsAndNothingIsWritten() {
        when(store.get(KEY, 5_242_880)).thenThrow(new MediaStore.TooLargeException());

        assertThatCode(() -> service.thumbnail(CONVERSATION, 7, MEDIA_ID)).doesNotThrowAnyException();

        verify(processing).thumbnailFailed(CONVERSATION, 7);
        verify(store, never()).put(anyString(), any(), anyString());
    }

    @Test
    void garbageBytesFailWithoutAnExceptionAndNothingIsWritten() {
        var garbage = new byte[2048];
        Arrays.fill(garbage, (byte) 7);
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.of(garbage));

        assertThatCode(() -> service.thumbnail(CONVERSATION, 7, MEDIA_ID)).doesNotThrowAnyException();

        verify(processing).thumbnailFailed(CONVERSATION, 7);
        verify(store, never()).put(anyString(), any(), anyString());
    }

    @Test
    void anErrorWhileMakingTheThumbnailEndsFailedAndNothingEscapes() throws Exception {
        var maker = mock(ThumbnailMaker.class);
        when(maker.make(any())).thenThrow(new OutOfMemoryError("Java heap space"));
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.of(new byte[] {1}));
        var guarded = new ThumbnailService(store, processing, maker, MediaTestProperties.DEFAULTS);

        assertThatCode(() -> guarded.thumbnail(CONVERSATION, 7, MEDIA_ID)).doesNotThrowAnyException();

        verify(processing).thumbnailFailed(CONVERSATION, 7);
        verify(store, never()).put(anyString(), any(), anyString());
    }

    @Test
    void aMalformedMediaIdFailsWithoutAskingTheStore() {
        service.thumbnail(CONVERSATION, 7, "not-a-uuid");

        verify(processing).thumbnailFailed(CONVERSATION, 7);
        verifyNoInteractions(store);
    }

    @Test
    void aTransientStoreErrorOnReadEscapesForRetryAndTheMessageStaysPending() {
        when(store.get(KEY, 5_242_880))
                .thenThrow(S3Exception.builder()
                        .statusCode(503)
                        .message("slow down")
                        .build());

        assertThatThrownBy(() -> service.thumbnail(CONVERSATION, 7, MEDIA_ID)).isInstanceOf(S3Exception.class);

        verifyNoInteractions(processing);
    }

    @Test
    void aTransientStoreErrorOnWriteEscapesForRetryAndTheMessageStaysPending() throws Exception {
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.of(png(10, 10)));
        doThrow(S3Exception.builder().statusCode(500).build()).when(store).put(anyString(), any(), anyString());

        assertThatThrownBy(() -> service.thumbnail(CONVERSATION, 7, MEDIA_ID)).isInstanceOf(S3Exception.class);

        verifyNoInteractions(processing);
    }

    @Test
    void theSameEventTwiceDoesTheSameThingTwiceWithoutError() throws Exception {
        when(store.get(KEY, 5_242_880)).thenReturn(Optional.of(png(50, 40)));

        service.thumbnail(CONVERSATION, 7, MEDIA_ID);
        service.thumbnail(CONVERSATION, 7, MEDIA_ID);

        // Same key, same report: the thumbnail is overwritten in place and messaging ignores the second READY.
        verify(store, times(2)).put(eq(THUMB_KEY), any(), eq("image/jpeg"));
        verify(processing, times(2)).thumbnailReady(CONVERSATION, 7, 50, 40, THUMB_KEY);
    }

    private static byte[] png(int w, int h) throws Exception {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(Color.ORANGE);
        g.fillRect(0, 0, w, h);
        g.dispose();
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }
}
