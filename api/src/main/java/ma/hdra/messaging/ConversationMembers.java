package ma.hdra.messaging;

import java.util.List;

/** Story 2.1, public API: who receives a conversation's messages (the fan-out asks it per message). */
public interface ConversationMembers {

    /** The member user ids; empty for an unknown or malformed conversation id. */
    List<String> memberIds(String conversationId);
}
