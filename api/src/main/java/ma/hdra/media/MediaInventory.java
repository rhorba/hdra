package ma.hdra.media;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Story 5.3, public API for the orphan media sweep: what the store holds under the media layout, and a bulk delete.
 * The sweep pairs each object with the image key a message would record ({@code media.key}): an image is its own, a
 * thumbnail is its image's, so a thumbnail goes whenever its image has no message.
 */
public interface MediaInventory {

    /** Largest page {@link #list} returns and largest batch {@link #delete} takes (S3's DeleteObjects limit). */
    int MAX_BATCH = 1000;

    /** One stored object. {@code imageKey} is empty for a key outside the media layout: such objects are never swept. */
    record StoredMedia(String key, Instant lastModified, Optional<String> imageKey) {}

    /** One page of the listing; {@code next} is null on the last page. */
    record Page(List<StoredMedia> objects, String next) {}

    /**
     * Up to {@code limit} objects under {@code media/}, in key order, from where {@code token} (a previous page's
     * {@code next}, or null) left off.
     *
     * @throws RuntimeException when the store cannot be reached
     */
    Page list(String token, int limit);

    /**
     * Removes the objects at {@code keys} (at most {@link #MAX_BATCH}). Keys outside the media layout are refused, so
     * the sweep can never touch anything else in the bucket.
     *
     * @throws IllegalArgumentException for a key outside the layout
     * @throws RuntimeException when the store fails
     */
    void delete(List<String> keys);
}
