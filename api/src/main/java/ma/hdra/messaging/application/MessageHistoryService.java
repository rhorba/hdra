package ma.hdra.messaging.application;

import java.time.Instant;
import java.util.List;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Story 1.5: a member's history, newest first, only messages sent after they joined (database doc §3.6). Non-members
 * and unknown ids get NOT_FOUND alike (security doc §1).
 */
@Service
public class MessageHistoryService {

    private static final Logger log = LoggerFactory.getLogger(MessageHistoryService.class);

    /**
     * One message as its reader sees it. {@code body} is null exactly when {@code unreadable}. {@code media} is set for
     * IMAGE messages only (story 4.1), in the same shape as the live {@code msg} frame.
     */
    public record Entry(
            long seq,
            String senderId,
            String clientMsgId,
            MessageType type,
            String body,
            boolean unreadable,
            Instant createdAt,
            MessageStored.Media media) {

        /** Plaintext is never logged (database doc §3.4): the body shows by length only. */
        @Override
        public String toString() {
            return "Entry[seq=" + seq + ", senderId=" + senderId + ", clientMsgId=" + clientMsgId + ", type=" + type
                    + ", " + (unreadable ? "unreadable" : "body=" + body.length() + " chars") + "]";
        }
    }

    /** {@code nextBeforeSeq} is the {@code beforeSeq} of the next older page, or null when there is none. */
    public record Page(List<Entry> messages, Long nextBeforeSeq) {}

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final BodyCipher cipher;

    MessageHistoryService(ConversationRepository conversations, MessageRepository messages, BodyCipher cipher) {
        this.conversations = conversations;
        this.messages = messages;
        this.cipher = cipher;
    }

    /**
     * @param beforeSeq exclusive upper bound; null starts from the newest message
     * @param limit 1–100, checked by the web adapter
     */
    public Page page(String me, String rawConversationId, Long beforeSeq, int limit) {
        if (rawConversationId == null || !ObjectId.isValid(rawConversationId)) {
            throw ConversationRuleException.notFound();
        }
        // The canonical form the bodies were sealed under (AAD), whatever case the caller used.
        var conversationId = new ObjectId(rawConversationId).toHexString();
        long afterSeq = conversations
                .findById(conversationId)
                .flatMap(c -> c.member(me))
                .orElseThrow(ConversationRuleException::notFound)
                .joinedSeq();
        long before = beforeSeq == null ? Long.MAX_VALUE : beforeSeq;
        if (before <= afterSeq + 1) {
            return new Page(List.of(), null);
        }
        var entries = messages.findPage(conversationId, afterSeq, before, limit).stream()
                .map(m -> read(cipher, m))
                .toList();
        // A full page may have older messages behind it, unless it already reaches the oldest visible seq.
        Long next = null;
        if (entries.size() == limit) {
            long lowest = entries.getLast().seq();
            next = lowest > afterSeq + 1 ? lowest : null;
        }
        return new Page(entries, next);
    }

    /** Story 3.1 shares this with sync: one unreadable body never hides the rest. */
    static Entry read(BodyCipher cipher, Message m) {
        String body = null;
        try {
            // Story 4.4: a DELETE event or a tombstone has no body; it reads as unreadable, without a warning.
            if (!m.hasNoBody()) {
                body = cipher.open(m.conversationId(), m.bodyEnc(), m.keyVersion());
            }
        } catch (IllegalStateException unreadable) {
            // One bad body must not hide the rest of the conversation. Ids only: never the ciphertext or plaintext.
            log.warn(
                    "Unreadable message body: conversationId={} seq={} keyVersion={}",
                    m.conversationId(),
                    m.seq(),
                    m.keyVersion());
        }
        return new Entry(
                m.seq(),
                m.senderId(),
                m.clientMsgId(),
                m.type(),
                body,
                body == null,
                m.createdAt(),
                m.media() == null ? null : m.media().toWire());
    }
}
