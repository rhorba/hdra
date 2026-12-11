package ma.hdra.media.application;

import java.util.UUID;
import java.util.regex.Pattern;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MessageSender;
import org.springframework.stereotype.Service;

/**
 * Story 4.1: a member asks to see an image and gets a short-lived GET URL straight to the store (bytes never pass
 * through the API). Checks run in the order presign uses: the request's own shape first (a 400 says nothing about the
 * conversation), then membership, where a non-member, an unknown id and a malformed id all get the same NOT_FOUND and
 * the store is not asked anything. Only then may "Media not found." tell a member that nothing was uploaded.
 */
@Service
public class MediaViewService {

    public static final String FULL = "full";
    public static final String THUMB = "thumb";

    private static final Pattern MEDIA_ID = Pattern.compile(MessageSender.MEDIA_ID_PATTERN);

    private final MediaStore store;
    private final ConversationMembers members;
    private final MediaProperties properties;

    MediaViewService(MediaStore store, ConversationMembers members, MediaProperties properties) {
        this.store = store;
        this.members = members;
        this.properties = properties;
    }

    /**
     * @param variant {@value #FULL} or {@value #THUMB}; a thumbnail not made yet falls back to the full image
     */
    public MediaStore.Presigned view(String userId, String conversationId, String mediaId, String variant) {
        if (mediaId == null || !MEDIA_ID.matcher(mediaId).matches()) {
            throw MediaRuleException.invalid("mediaId must be a media id from presign.");
        }
        if (!FULL.equals(variant) && !THUMB.equals(variant)) {
            throw MediaRuleException.invalid("variant must be full or thumb.");
        }
        if (!members.membersOf(conversationId).contains(userId)) {
            throw MediaRuleException.notFound();
        }
        var key = MediaKeys.keyOf(conversationId, UUID.fromString(mediaId));
        if (store.head(key).isEmpty()) {
            throw MediaRuleException.mediaNotFound();
        }
        if (THUMB.equals(variant)) {
            var thumb = MediaKeys.thumbKeyOf(key);
            if (store.head(thumb).isPresent()) {
                return store.presignGet(thumb, properties.urlTtl());
            }
        }
        return store.presignGet(key, properties.urlTtl());
    }
}
