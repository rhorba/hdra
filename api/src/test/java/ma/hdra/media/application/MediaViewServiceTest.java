package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ma.hdra.messaging.ConversationMembers;
import org.junit.jupiter.api.Test;

/** Story 4.1: a member gets a short-lived GET URL for an image or its thumbnail; anyone else learns nothing. */
class MediaViewServiceTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";
    static final String KEY = "media/" + CONVERSATION + "/" + MEDIA_ID;

    record Get(String key, Duration ttl) {}

    final Map<String, MediaStore.StoredObject> objects = new HashMap<>();
    final List<String> heads = new ArrayList<>();
    final List<Get> gets = new ArrayList<>();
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
            gets.add(new Get(key, ttl));
            return new Presigned(URI.create("http://store/" + key + "?X-Amz-Signature=s"), Instant.ofEpochMilli(9));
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
    };
    final ConversationMembers members =
            (conversationId, seq) -> conversationId.equalsIgnoreCase(CONVERSATION) ? List.of("amina") : List.of();
    final MediaViewService service = new MediaViewService(store, members, MediaTestProperties.DEFAULTS);

    @Test
    void aMemberGetsATenMinuteUrlForTheFullImage() {
        objects.put(KEY, new MediaStore.StoredObject(10, "image/png"));

        var url = service.view("amina", CONVERSATION, MEDIA_ID, "full");

        assertThat(url.url()).isEqualTo(URI.create("http://store/" + KEY + "?X-Amz-Signature=s"));
        assertThat(url.expiresAt()).isEqualTo(Instant.ofEpochMilli(9));
        assertThat(gets).containsExactly(new Get(KEY, Duration.ofMinutes(10)));
    }

    @Test
    void theConversationIdIsCanonicalised() {
        objects.put(KEY, new MediaStore.StoredObject(10, "image/png"));

        service.view("amina", CONVERSATION.toUpperCase(), MEDIA_ID, "full");

        assertThat(gets).extracting(Get::key).containsExactly(KEY);
    }

    @Test
    void theThumbnailIsServedWhenItExists() {
        objects.put(KEY, new MediaStore.StoredObject(10, "image/png"));
        objects.put(MediaKeys.thumbKeyOf(KEY), new MediaStore.StoredObject(3, "image/jpeg"));

        service.view("amina", CONVERSATION, MEDIA_ID, "thumb");

        assertThat(gets).extracting(Get::key).containsExactly(KEY + "-thumb");
    }

    @Test
    void theFullImageStandsInForAThumbnailNotMadeYet() {
        objects.put(KEY, new MediaStore.StoredObject(10, "image/png"));

        service.view("amina", CONVERSATION, MEDIA_ID, "thumb");

        assertThat(gets).extracting(Get::key).containsExactly(KEY);
    }

    @Test
    void aMissingImageIsMediaNotFoundForAMember() {
        assertThatThrownBy(() -> service.view("amina", CONVERSATION, MEDIA_ID, "full"))
                .isInstanceOfSatisfying(
                        MediaRuleException.class,
                        e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.NOT_FOUND))
                .hasMessage("Media not found.");
        assertThat(gets).isEmpty();
    }

    @Test
    void aNonMemberAnUnknownAndAMalformedIdAreConversationNotFoundAndTheStoreIsNotAsked() {
        objects.put(KEY, new MediaStore.StoredObject(10, "image/png"));
        for (var attempt : List.of(
                new String[] {"stranger", CONVERSATION},
                new String[] {"amina", "65a1b2c3d4e5f6a7b8c9d0ff"},
                new String[] {"amina", "not-an-id"})) {
            assertThatThrownBy(() -> service.view(attempt[0], attempt[1], MEDIA_ID, "full"))
                    .isInstanceOfSatisfying(
                            MediaRuleException.class,
                            e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.NOT_FOUND))
                    .hasMessage("Conversation not found.");
        }
        assertThat(heads).isEmpty();
        assertThat(gets).isEmpty();
    }

    @Test
    void aMalformedMediaIdOrVariantIsInvalidBeforeMembershipIsChecked() {
        for (var attempt : List.of(
                new String[] {MEDIA_ID.toUpperCase(), "full"},
                new String[] {"../x", "full"},
                new String[] {MEDIA_ID, "FULL"},
                new String[] {MEDIA_ID, "original"},
                new String[] {MEDIA_ID, ""})) {
            assertThatThrownBy(() -> service.view("stranger", "not-an-id", attempt[0], attempt[1]))
                    .as("%s %s", attempt[0], attempt[1])
                    .isInstanceOfSatisfying(
                            MediaRuleException.class,
                            e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.INVALID));
        }
        assertThat(heads).isEmpty();
    }

    @Test
    void theThumbnailKeyIsTheFullKeyWithASuffix() {
        assertThat(MediaKeys.thumbKeyOf(KEY)).isEqualTo(KEY + "-thumb");
    }
}
