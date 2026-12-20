package ma.hdra.media.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import ma.hdra.messaging.ConversationMembers;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Story 4.1: presign rules (security doc: jpeg/png/webp, 5 MB, key bound to the conversation, members only). */
class PresignServiceTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";

    record Put(String key, String mime, long size, Duration ttl) {}

    static class FakeStore implements MediaStore {
        final List<Put> puts = new ArrayList<>();

        @Override
        public Presigned presignPut(String key, String mime, long size, Duration ttl) {
            puts.add(new Put(key, mime, size, ttl));
            return new Presigned(URI.create("http://store/" + key), Instant.ofEpochMilli(1_000));
        }

        @Override
        public Optional<StoredObject> head(String key) {
            return Optional.empty();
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
    }

    final MediaProperties properties = new MediaProperties(
            "hdra-media",
            "eu-west-3",
            "",
            "",
            false,
            false,
            5_242_880,
            List.of("image/jpeg", "image/png", "image/webp"),
            Duration.ofMinutes(10));
    final FakeStore store = new FakeStore();
    final ConversationMembers members =
            (conversationId, seq) -> conversationId.equalsIgnoreCase(CONVERSATION) ? List.of("amina") : List.of();
    final PresignService service = new PresignService(store, members, properties);

    @Test
    void aMemberGetsAPutUrlBoundToTheConversationTypeAndSize() {
        var upload = service.presign("amina", CONVERSATION, "image/png", 1234);

        assertThat(upload.method()).isEqualTo("PUT");
        assertThat(upload.headers()).isEqualTo(Map.of("Content-Type", "image/png"));
        assertThat(upload.expiresAt()).isEqualTo(Instant.ofEpochMilli(1_000));
        assertThat(UUID.fromString(upload.mediaId()).version()).isEqualTo(4);
        assertThat(store.puts)
                .containsExactly(new Put(
                        "media/" + CONVERSATION + "/" + upload.mediaId(), "image/png", 1234, Duration.ofMinutes(10)));
        assertThat(upload.uploadUrl())
                .isEqualTo(URI.create("http://store/" + store.puts.getFirst().key()));
    }

    @Test
    void everyUploadGetsItsOwnMediaId() {
        var first = service.presign("amina", CONVERSATION, "image/jpeg", 1);
        var second = service.presign("amina", CONVERSATION, "image/jpeg", 1);

        assertThat(first.mediaId()).isNotEqualTo(second.mediaId());
    }

    @Test
    void theKeyUsesTheCanonicalLowerCaseConversationId() {
        var upload = service.presign("amina", CONVERSATION.toUpperCase(), "image/webp", 5_242_880);

        assertThat(store.puts.getFirst().key()).isEqualTo("media/" + CONVERSATION + "/" + upload.mediaId());
    }

    @Test
    void keyOfJoinsPrefixConversationAndMediaId() {
        var mediaId = UUID.fromString("0b6b0a4e-5a0e-4f43-9f4e-1d6f0a3c2b11");

        assertThat(PresignService.keyOf("65A1B2C3D4E5F6A7B8C9D0E1", mediaId))
                .isEqualTo("media/65a1b2c3d4e5f6a7b8c9d0e1/0b6b0a4e-5a0e-4f43-9f4e-1d6f0a3c2b11");
    }

    @ParameterizedTest
    @ValueSource(strings = {"image/gif", "image/svg+xml", "text/html", "IMAGE/PNG", ""})
    void aTypeOutsideTheListIsInvalid(String mime) {
        assertThatThrownBy(() -> service.presign("amina", CONVERSATION, mime, 10))
                .isInstanceOfSatisfying(
                        MediaRuleException.class, e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.INVALID))
                .hasMessage("mime must be one of image/jpeg, image/png, image/webp.");
        assertThat(store.puts).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(longs = {0, -1, 5_242_881, Long.MAX_VALUE})
    void aSizeOutsideOneByteToFiveMegabytesIsInvalid(long size) {
        assertThatThrownBy(() -> service.presign("amina", CONVERSATION, "image/jpeg", size))
                .isInstanceOfSatisfying(
                        MediaRuleException.class, e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.INVALID))
                .hasMessage("size must be between 1 and 5242880 bytes.");
        assertThat(store.puts).isEmpty();
    }

    @Test
    void aNonMemberAnUnknownAndAMalformedIdAreAllNotFoundAndNothingIsPresigned() {
        for (var attempt : List.of(
                new String[] {"stranger", CONVERSATION},
                new String[] {"amina", "65a1b2c3d4e5f6a7b8c9d0ff"},
                new String[] {"amina", "not-an-id"})) {
            assertThatThrownBy(() -> service.presign(attempt[0], attempt[1], "image/jpeg", 10))
                    .isInstanceOfSatisfying(
                            MediaRuleException.class,
                            e -> assertThat(e.kind()).isEqualTo(MediaRuleException.Kind.NOT_FOUND))
                    .hasMessage("Conversation not found.");
        }
        assertThat(store.puts).isEmpty();
    }

    @Test
    void presignedUrlsAreNotPrintedInToString() {
        var presigned = new MediaStore.Presigned(URI.create("http://store/k?X-Amz-Signature=secret"), Instant.EPOCH);
        var upload = service.presign("amina", CONVERSATION, "image/png", 1);

        assertThat(presigned.toString()).doesNotContain("secret").doesNotContain("http://");
        assertThat(upload.toString()).doesNotContain("http://").contains(upload.mediaId());
    }
}
