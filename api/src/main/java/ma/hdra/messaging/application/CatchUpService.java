package ma.hdra.messaging.application;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import ma.hdra.messaging.CatchUp;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Story 5.2: the unread window for the AI catch-up. Membership first, with the same NOT_FOUND for a non-member, an
 * unknown and a malformed id; then GROUP and opted in. The window starts after the higher of the read cursor and the
 * join point (database doc §3.6), so a member never sees what was sent before they joined, and ends at
 * {@code lastSeq}. A client-given {@code afterSeq} replaces the read cursor, never the join point.
 */
@Service
class CatchUpService implements CatchUp {

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final BodyCipher cipher;

    CatchUpService(ConversationRepository conversations, MessageRepository messages, BodyCipher cipher) {
        this.conversations = conversations;
        this.messages = messages;
        this.cipher = cipher;
    }

    @Override
    public String ensureSummarisable(String userId, String conversationId) {
        return summarisable(userId, conversationId).id();
    }

    @Override
    public Window unread(String userId, String conversationId, Long afterSeq) {
        var conversation = summarisable(userId, conversationId);
        var mine = conversations
                .findCursors(conversation.id(), userId)
                .orElseThrow(Refused::notFound); // removed since the first read
        long lastRead = mine.lastReadSeq() == null ? 0 : mine.lastReadSeq();
        long from = afterSeq == null ? lastRead : afterSeq;
        long after = Math.max(from, mine.joinedSeq());
        if (conversation.lastSeq() <= after) {
            return new Window(List.of());
        }
        // Newest first, DELETE events already left out by the query; read with the history rules (a body that does
        // not open is logged by ids and skipped).
        var lines = new ArrayList<Line>();
        for (var m : messages.findPage(conversation.id(), after, conversation.lastSeq() + 1, MAX_MESSAGES)) {
            if (m.type() != MessageType.TEXT || m.hasNoBody()) {
                continue;
            }
            var entry = MessageHistoryService.read(cipher, m);
            if (entry.body() != null) {
                lines.add(new Line(m.seq(), m.senderId(), entry.body()));
            }
        }
        Collections.reverse(lines);
        return new Window(lines);
    }

    private Conversation summarisable(String userId, String rawConversationId) {
        if (userId == null || rawConversationId == null || !ObjectId.isValid(rawConversationId)) {
            throw Refused.notFound();
        }
        // The canonical form the bodies were sealed under (AAD), whatever case the caller used.
        var conversation = conversations
                .findById(new ObjectId(rawConversationId).toHexString())
                .filter(c -> c.member(userId).isPresent())
                .orElseThrow(Refused::notFound);
        if (conversation.type() != ConversationType.GROUP) {
            throw Refused.direct();
        }
        if (!conversation.summaryEnabled()) {
            throw Refused.summaryOff();
        }
        return conversation;
    }
}
