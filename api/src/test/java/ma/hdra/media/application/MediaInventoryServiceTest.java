package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Story 5.3: the orphan sweep's view of the store, and the layout guard on its deletes. */
class MediaInventoryServiceTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";
    static final String IMAGE = MediaKeys.keyOf(CONVERSATION, UUID.fromString("0f8fad5b-d9cb-469f-a165-70867728950e"));

    final List<String> listedPrefixes = new ArrayList<>();
    final List<List<String>> deletes = new ArrayList<>();
    final Instant when = Instant.parse("2026-12-01T10:00:00Z");

    final MediaStore store = new MediaStore() {
        @Override
        public Presigned presignPut(String key, String mime, long size, Duration ttl) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<StoredObject> head(String key) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Presigned presignGet(String key, Duration ttl) {
            return new Presigned(URI.create("http://store"), when);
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
            listedPrefixes.add(prefix + "|" + token + "|" + limit);
            return new Page(
                    List.of(
                            new Listed(IMAGE, when),
                            new Listed(MediaKeys.thumbKeyOf(IMAGE), when),
                            new Listed("media/" + CONVERSATION + "/not-a-uuid", when),
                            new Listed("media/ABC/" + UUID.randomUUID(), when),
                            new Listed(IMAGE + "-thumb-thumb", when)),
                    "next");
        }

        @Override
        public void deleteAll(List<String> keys) {
            deletes.add(keys);
        }

        @Override
        public void delete(String key) {
            throw new UnsupportedOperationException();
        }
    };

    final MediaInventoryService inventory = new MediaInventoryService(store);

    @Test
    void listsUnderMediaAndPairsEachObjectWithItsImageKey() {
        var page = inventory.list("tok", 1000);

        assertThat(listedPrefixes).containsExactly("media/|tok|1000");
        assertThat(page.next()).isEqualTo("next");
        assertThat(page.objects())
                .extracting(o -> o.imageKey().orElse("-"))
                .containsExactly(IMAGE, IMAGE, "-", "-", "-");
        assertThat(page.objects().get(0).lastModified()).isEqualTo(when);
    }

    @Test
    void refusesPageSizesOutsideOneToAThousand() {
        assertThatThrownBy(() -> inventory.list(null, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventory.list(null, 1001)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deletesOnlyKeysInsideTheLayout() {
        inventory.delete(List.of(IMAGE, MediaKeys.thumbKeyOf(IMAGE)));
        assertThat(deletes).containsExactly(List.of(IMAGE, MediaKeys.thumbKeyOf(IMAGE)));

        assertThatThrownBy(() -> inventory.delete(List.of(IMAGE, "avatars/someone.png")))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> inventory.delete(java.util.Collections.nCopies(1001, IMAGE)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(deletes).hasSize(1);
    }
}
