package ma.hdra.messaging;

import java.util.List;

/** Story 2.1, public API: who is in a conversation (the fan-out asks it per message, presence per request). */
public interface ConversationMembers {

    /**
     * The current members who may see message {@code seq}: those whose {@code joinedSeq} is below it (database doc
     * §3.6), so a member added after the send never gets it live, even when fan-out runs late or a record is
     * redelivered. Empty for an unknown or malformed conversation id.
     */
    List<String> recipientsOf(String conversationId, long seq);

    /** Story 2.3: every current member. Empty for an unknown or malformed conversation id. */
    default List<String> membersOf(String conversationId) {
        return recipientsOf(conversationId, Long.MAX_VALUE);
    }
}
