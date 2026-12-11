package ma.hdra.messaging;

/**
 * Story 4.1, public API: the thumbnail job (media module) reports how an IMAGE message's processing ended. An image is
 * settled once: only a message whose media is still PENDING changes, so a replayed event after READY or FAILED is a
 * no-op (database doc §media). Malformed arguments change nothing.
 */
public interface MediaProcessing {

    /**
     * PENDING → READY, with the size measured from the stored image (replacing the client's claim) and the thumbnail's
     * store key.
     */
    void thumbnailReady(String conversationId, long seq, int w, int h, String thumbKey);

    /** PENDING → FAILED: the stored object is missing or not an image the job can read. Clients show the full image. */
    void thumbnailFailed(String conversationId, long seq);
}
