package ma.hdra.media.application;

import java.util.Locale;
import java.util.UUID;

/**
 * Story 4.1: where media lives in the store. One place for the layout, so presign, the IMAGE send check, the view URLs
 * and the thumbnail job all agree.
 */
public final class MediaKeys {

    private MediaKeys() {}

    /**
     * {@code media/{conversationId}/{mediaId}}. The prefix binds an object to its conversation; lower-casing makes the
     * id the canonical hex form whatever case the client sent (callers pass a valid ObjectId).
     */
    public static String keyOf(String conversationId, UUID mediaId) {
        return "media/" + conversationId.toLowerCase(Locale.ROOT) + "/" + mediaId;
    }

    /** The thumbnail of the object at {@code key}, written as JPEG by the thumbnail job. */
    public static String thumbKeyOf(String key) {
        return key + "-thumb";
    }
}
