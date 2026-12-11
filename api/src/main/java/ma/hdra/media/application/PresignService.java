package ma.hdra.media.application;

import java.net.URI;
import java.time.Instant;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import ma.hdra.messaging.ConversationMembers;
import org.springframework.stereotype.Service;

/**
 * Story 4.1: a member asks to upload an image into a conversation and gets a short-lived PUT URL straight to the store.
 * Security doc: only {@code image/jpeg|png|webp} up to 5 MB, and the key prefix is bound to the conversation, so a later
 * IMAGE send can check that the object belongs where it is sent.
 */
@Service
public class PresignService {

    /** What the client needs to upload: PUT {@code uploadUrl} with exactly these headers and {@code size} bytes. */
    public record Upload(String mediaId, URI uploadUrl, String method, Map<String, String> headers, Instant expiresAt) {

        /** The URL is a bearer credential, so it is never printed. */
        @Override
        public String toString() {
            return "Upload[mediaId=" + mediaId + ", expiresAt=" + expiresAt + "]";
        }
    }

    private final MediaStore store;
    private final ConversationMembers members;
    private final MediaProperties properties;

    PresignService(MediaStore store, ConversationMembers members, MediaProperties properties) {
        this.store = store;
        this.members = members;
        this.properties = properties;
    }

    /**
     * Checks the type and size first (a 400 says nothing about the conversation), then membership: a non-member, an
     * unknown id and a malformed id all get NOT_FOUND alike, and nothing is presigned.
     */
    public Upload presign(String userId, String conversationId, String mime, long size) {
        if (!properties.allowedTypes().contains(mime)) {
            throw MediaRuleException.invalid(
                    "mime must be one of " + String.join(", ", properties.allowedTypes()) + ".");
        }
        if (size < 1 || size > properties.maxBytes()) {
            throw MediaRuleException.invalid("size must be between 1 and " + properties.maxBytes() + " bytes.");
        }
        if (!members.membersOf(conversationId).contains(userId)) {
            throw MediaRuleException.notFound();
        }
        var mediaId = UUID.randomUUID();
        var presigned = store.presignPut(keyOf(conversationId, mediaId), mime, size, properties.urlTtl());
        return new Upload(
                mediaId.toString(), presigned.url(), "PUT", Map.of("Content-Type", mime), presigned.expiresAt());
    }

    /**
     * {@code media/{conversationId}/{mediaId}}. The id has passed the membership check, so it is a valid ObjectId;
     * lower-casing makes it the canonical hex form whatever case the client sent.
     */
    static String keyOf(String conversationId, UUID mediaId) {
        return "media/" + conversationId.toLowerCase(Locale.ROOT) + "/" + mediaId;
    }
}
