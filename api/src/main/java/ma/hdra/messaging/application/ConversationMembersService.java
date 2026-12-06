package ma.hdra.messaging.application;

import java.util.List;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.domain.Member;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

@Service
class ConversationMembersService implements ConversationMembers {

    private final ConversationRepository conversations;

    ConversationMembersService(ConversationRepository conversations) {
        this.conversations = conversations;
    }

    @Override
    public List<String> recipientsOf(String conversationId, long seq) {
        if (conversationId == null || !ObjectId.isValid(conversationId)) {
            return List.of();
        }
        return conversations
                .findById(conversationId)
                .map(c -> c.members().stream()
                        .filter(m -> m.joinedSeq() < seq)
                        .map(Member::userId)
                        .toList())
                .orElse(List.of());
    }
}
