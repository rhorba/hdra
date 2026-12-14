package ma.hdra.media.application;

import java.util.Optional;
import java.util.UUID;
import ma.hdra.messaging.MediaObjects;
import org.springframework.stereotype.Service;

/**
 * Story 4.1: messaging asks this before storing an IMAGE message. The key is built from the conversation the message is
 * sent to, so an object uploaded under another conversation is simply not found there. The store's HEAD is the source of
 * truth for type and size: the presigned PUT signed both, but a client could still have uploaded through another path.
 */
@Service
class MediaObjectsService implements MediaObjects {

    private final MediaStore store;
    private final MediaProperties properties;

    MediaObjectsService(MediaStore store, MediaProperties properties) {
        this.store = store;
        this.properties = properties;
    }

    @Override
    public Optional<Attached> verify(String conversationId, String mediaId) {
        var key = MediaKeys.keyOf(conversationId, UUID.fromString(mediaId));
        return store.head(key)
                .filter(o ->
                        o.contentType() != null && properties.allowedTypes().contains(o.contentType()))
                .filter(o -> o.size() >= 1 && o.size() <= properties.maxBytes())
                .map(o -> new Attached(key, o.contentType(), o.size()));
    }

    /** The thumbnail by its layout name, recorded on the message or not: the job may have written it but not said so. */
    @Override
    public void discard(String key) {
        store.delete(key);
        store.delete(MediaKeys.thumbKeyOf(key));
    }
}
