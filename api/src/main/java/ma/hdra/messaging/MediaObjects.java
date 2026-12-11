package ma.hdra.messaging;

import java.util.Optional;

/**
 * Story 4.1, an SPI the media module implements: does the store hold an acceptable image under this conversation's
 * prefix? It lives here, not in media, because media already depends on messaging ({@link ConversationMembers}); the
 * other way round would be a cycle (ADR-1).
 */
public interface MediaObjects {

    /** The object an IMAGE message may point at: its store key, and the type and size the store reports. */
    record Attached(String key, String mime, long size) {}

    /**
     * Present only if an object exists at {@code media/{conversationId}/{mediaId}} with an allowed type and a size
     * within the limit. Callers check membership first, so the answer never tells an outsider anything.
     *
     * @param conversationId canonical (lower-case hex)
     * @param mediaId canonical UUID, already pattern-checked
     * @throws RuntimeException when the store cannot be reached; the caller answers UNAVAILABLE
     */
    Optional<Attached> verify(String conversationId, String mediaId);
}
