package ma.hdra.media.application;

import java.util.UUID;
import ma.hdra.messaging.MediaProcessing;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Story 4.1: makes the thumbnail of one IMAGE message and reports the outcome to messaging. The object is read back
 * from the store bounded by the upload limit, so it is at most 5 MB however it got there. Anything permanent (missing
 * object, too large, not a JPEG/PNG/WebP, corrupt, over the pixel cap, or any Error) ends as FAILED, logged by ids
 * only, and returns normally: retrying the same bytes cannot help. A store that fails or cannot be reached throws, so
 * the listener's error handler retries with backoff and then skips; the message stays PENDING and the thumb view falls
 * back to the full image.
 */
@Service
public class ThumbnailService {

    private static final Logger log = LoggerFactory.getLogger(ThumbnailService.class);

    static final String JPEG = "image/jpeg";

    private final MediaStore store;
    private final MediaProcessing processing;
    private final ThumbnailMaker maker;
    private final MediaProperties properties;

    public ThumbnailService(
            MediaStore store, MediaProcessing processing, ThumbnailMaker maker, MediaProperties properties) {
        this.store = store;
        this.processing = processing;
        this.maker = maker;
        this.properties = properties;
    }

    /**
     * @param mediaId the id the message carries; the store key is derived from it as everywhere else
     * @throws RuntimeException only for a transient store error, so the caller may retry
     */
    public void thumbnail(String conversationId, long seq, String mediaId) {
        try {
            make(conversationId, seq, mediaId);
        } catch (Error e) {
            // Last line of defence: Spring Kafka hands only exceptions to its error handler. An Error escaping here
            // would stop the container with the offset uncommitted, and the same record would then stop every node
            // in turn. Whatever caused it, this record ends as FAILED instead.
            fail(conversationId, seq, "error: " + e.getClass().getSimpleName());
        }
    }

    private void make(String conversationId, long seq, String mediaId) {
        String key;
        try {
            key = MediaKeys.keyOf(conversationId, UUID.fromString(mediaId));
        } catch (IllegalArgumentException | NullPointerException e) {
            fail(conversationId, seq, "malformed media id");
            return;
        }
        byte[] bytes;
        try {
            var stored = store.get(key, properties.maxBytes());
            if (stored.isEmpty()) {
                fail(conversationId, seq, "missing object");
                return;
            }
            bytes = stored.get();
        } catch (MediaStore.TooLargeException e) {
            fail(conversationId, seq, "too large");
            return;
        }
        ThumbnailMaker.Thumbnail thumbnail;
        try {
            thumbnail = maker.make(bytes);
        } catch (ThumbnailMaker.UnusableImageException e) {
            fail(conversationId, seq, e.getMessage());
            return;
        }
        var thumbKey = MediaKeys.thumbKeyOf(key);
        store.put(thumbKey, thumbnail.jpeg(), JPEG);
        processing.thumbnailReady(conversationId, seq, thumbnail.width(), thumbnail.height(), thumbKey);
    }

    /** Ids and a fixed reason only: never the key, a URL or the bytes. */
    private void fail(String conversationId, long seq, String reason) {
        log.warn("Thumbnail failed: conversationId={} seq={} reason={}", conversationId, seq, reason);
        processing.thumbnailFailed(conversationId, seq);
    }
}
