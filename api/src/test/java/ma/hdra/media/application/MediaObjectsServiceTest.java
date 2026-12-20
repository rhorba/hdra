package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ma.hdra.messaging.MediaObjects.Attached;
import org.junit.jupiter.api.Test;

/** Story 4.1: an IMAGE send may only point at an allowed, in-limit object under its own conversation's prefix. */
class MediaObjectsServiceTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";
    static final String OTHER = "65a1b2c3d4e5f6a7b8c9d0ff";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";
    static final String KEY = "media/" + CONVERSATION + "/" + MEDIA_ID;

    final Map<String, MediaStore.StoredObject> objects = new HashMap<>();
    final List<String> heads = new ArrayList<>();
    final List<String> deletes = new ArrayList<>();
    final MediaStore store = new MediaStore() {
        @Override
        public Presigned presignPut(String key, String mime, long size, Duration ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<StoredObject> head(String key) {
            heads.add(key);
            return Optional.ofNullable(objects.get(key));
        }

        @Override
        public Presigned presignGet(String key, Duration ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<byte[]> get(String key, long maxBytes) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void put(String key, byte[] bytes, String contentType) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Page list(String prefix, String token, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void deleteAll(java.util.List<String> keys) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void delete(String key) {
            deletes.add(key);
        }
    };
    final MediaObjectsService service = new MediaObjectsService(store, MediaTestProperties.DEFAULTS);

    /** Story 4.4: the image and its thumbnail by layout name, whether or not a thumbnail was ever made. */
    @Test
    void discardDeletesTheImageAndItsThumbnail() {
        service.discard(KEY);

        assertThat(deletes).containsExactly(KEY, KEY + "-thumb");
    }

    @Test
    void anAllowedObjectWithinTheLimitIsAttachedWithWhatTheStoreReports() {
        objects.put(KEY, new MediaStore.StoredObject(2048, "image/png"));

        assertThat(service.verify(CONVERSATION, MEDIA_ID)).contains(new Attached(KEY, "image/png", 2048));
        assertThat(heads).containsExactly(KEY);
    }

    @Test
    void theLimitsAreInclusive() {
        objects.put(KEY, new MediaStore.StoredObject(5_242_880, "image/webp"));
        assertThat(service.verify(CONVERSATION, MEDIA_ID)).isPresent();

        objects.put(KEY, new MediaStore.StoredObject(1, "image/jpeg"));
        assertThat(service.verify(CONVERSATION, MEDIA_ID)).isPresent();
    }

    @Test
    void aMissingObjectIsNotAttached() {
        assertThat(service.verify(CONVERSATION, MEDIA_ID)).isEmpty();
    }

    @Test
    void anObjectUnderAnotherConversationsPrefixIsNotAttached() {
        objects.put("media/" + OTHER + "/" + MEDIA_ID, new MediaStore.StoredObject(10, "image/png"));

        assertThat(service.verify(CONVERSATION, MEDIA_ID)).isEmpty();
        assertThat(heads).containsExactly(KEY);
    }

    @Test
    void aDisallowedTypeIsNotAttached() {
        for (var type : java.util.Arrays.asList("image/gif", "text/html", "IMAGE/PNG", "", null)) {
            objects.put(KEY, new MediaStore.StoredObject(10, type));

            assertThat(service.verify(CONVERSATION, MEDIA_ID)).as("%s", type).isEmpty();
        }
    }

    @Test
    void anEmptyOrOversizedObjectIsNotAttached() {
        for (var size : List.of(0L, 5_242_881L)) {
            objects.put(KEY, new MediaStore.StoredObject(size, "image/png"));

            assertThat(service.verify(CONVERSATION, MEDIA_ID)).as("%s", size).isEmpty();
        }
    }

    @Test
    void aStoreFailurePropagates() {
        var failing = new MediaObjectsService(
                new MediaStore() {
                    @Override
                    public Presigned presignPut(String key, String mime, long size, Duration ttl) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public Optional<StoredObject> head(String key) {
                        throw new IllegalStateException("store down");
                    }

                    @Override
                    public Presigned presignGet(String key, Duration ttl) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public Optional<byte[]> get(String key, long maxBytes) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void put(String key, byte[] bytes, String contentType) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public Page list(String prefix, String token, int limit) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void deleteAll(java.util.List<String> keys) {
                        throw new UnsupportedOperationException();
                    }

                    @Override
                    public void delete(String key) {
                        throw new UnsupportedOperationException();
                    }
                },
                MediaTestProperties.DEFAULTS);

        assertThatThrownBy(() -> failing.verify(CONVERSATION, MEDIA_ID)).isInstanceOf(IllegalStateException.class);
    }
}
