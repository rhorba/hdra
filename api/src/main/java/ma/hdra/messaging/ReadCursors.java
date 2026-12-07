package ma.hdra.messaging;

/** Story 2.2, public API: a member's delivered/read cursors, which only move forward (database doc §3.3). */
public interface ReadCursors {

    /** What a receipt reports. READ implies DELIVERED. */
    enum Kind {
        DELIVERED,
        READ
    }

    /**
     * Raises the member's cursor for {@code kind} to {@code upToSeq} with {@code $max}, in one write that also checks
     * the membership and that the conversation already has a message {@code upToSeq}; READ raises the delivered cursor
     * too. Nothing changes for a non-member, an unknown or malformed id, {@code upToSeq} below 1 or above
     * {@code lastSeq}.
     *
     * @return true only if a cursor moved, so a repeated or late receipt is not fanned out again
     */
    boolean advance(String conversationId, String userId, long upToSeq, Kind kind);
}
