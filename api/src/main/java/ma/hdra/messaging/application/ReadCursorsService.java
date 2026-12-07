package ma.hdra.messaging.application;

import ma.hdra.messaging.ReadCursors;
import org.springframework.stereotype.Service;

@Service
class ReadCursorsService implements ReadCursors {

    private final ConversationRepository conversations;

    ReadCursorsService(ConversationRepository conversations) {
        this.conversations = conversations;
    }

    @Override
    public boolean advance(String conversationId, String userId, long upToSeq, Kind kind) {
        if (conversationId == null || userId == null || kind == null || upToSeq < 1) {
            return false;
        }
        return conversations.advanceCursors(conversationId, userId, upToSeq, kind == Kind.READ);
    }
}
