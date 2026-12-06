package ma.hdra.messaging;

import java.util.List;

/** Story 2.1, public API: who receives a conversation's messages (the fan-out asks it per message). */
public interface ConversationMembers {

    /**
     * The current members who may see message {@code seq}: those whose {@code joinedSeq} is below it (database doc
     * §3.6), so a member added after the send never gets it live, even when fan-out runs late or a record is
     * redelivered. Empty for an unknown or malformed conversation id.
     */
    List<String> recipientsOf(String conversationId, long seq);
}
