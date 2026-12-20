package ma.hdra.media.application;

import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import ma.hdra.media.MediaInventory;
import org.springframework.stereotype.Service;

/** Story 5.3: the media layout ({@link MediaKeys}) seen from the orphan sweep. */
@Service
class MediaInventoryService implements MediaInventory {

    static final String PREFIX = "media/";

    /** {@code media/{conversationId}/{mediaId}}, optionally {@code -thumb}: exactly what {@link MediaKeys} writes. */
    static final Pattern LAYOUT = Pattern.compile(
            "^(media/[0-9a-f]{24}/[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})(-thumb)?$");

    private final MediaStore store;

    MediaInventoryService(MediaStore store) {
        this.store = store;
    }

    @Override
    public Page list(String token, int limit) {
        if (limit < 1 || limit > MAX_BATCH) {
            throw new IllegalArgumentException("limit must be 1.." + MAX_BATCH);
        }
        var page = store.list(PREFIX, token, limit);
        var objects = page.objects().stream()
                .map(o -> new StoredMedia(o.key(), o.lastModified(), imageKeyOf(o.key())))
                .toList();
        return new Page(objects, page.next());
    }

    @Override
    public void delete(List<String> keys) {
        if (keys.size() > MAX_BATCH) {
            throw new IllegalArgumentException("At most " + MAX_BATCH + " keys per delete");
        }
        if (keys.stream().anyMatch(k -> imageKeyOf(k).isEmpty())) {
            throw new IllegalArgumentException("Key outside the media layout");
        }
        store.deleteAll(keys);
    }

    static Optional<String> imageKeyOf(String key) {
        var m = LAYOUT.matcher(key);
        return m.matches() ? Optional.of(m.group(1)) : Optional.empty();
    }
}
