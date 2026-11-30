package ma.hdra.messaging.application;

import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.domain.Conversation;

/** Port to the conversation store (Mongo adapter). */
public interface ConversationRepository {

    Optional<Conversation> findByDirectKey(String directKey);

    /** @throws DirectConversationExists when another request created the same DIRECT pair first. */
    Conversation insert(Conversation conversation);

    /** The member's conversations, most recently updated first. */
    List<Conversation> findForMember(String userId, int limit);

    /** Thrown by {@link #insert} when the unique {@code directKey} index refuses a second conversation per pair. */
    class DirectConversationExists extends RuntimeException {
        public DirectConversationExists(Throwable cause) {
            super(cause);
        }
    }
}
