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
 *
 * <p>Story 4.4: history never shows DELETE events (the repository leaves them out of the page query, so pages stay
 * full); a deleted message shows as a tombstone. Sync shows both.
 */
@Service
public class MessageHistoryService {

    private static final Logger log = LoggerFactory.getLogger(MessageHistoryService.class);

    /**
     * One message as its reader sees it. {@code media} is set for IMAGE messages only (story 4.1), in the same shape as
     * the live {@code msg} frame.
     *
     * <p>Story 4.4: {@code body} is null when {@code unreadable} (a body that would not open), and also for a DELETE
     * event ({@code targetSeq} set: the seq it deleted) and a tombstone ({@code deleted}, its original type kept, no
     * media). Neither of those is unreadable: there is nothing to decrypt.
     */
    public record Entry(
            long seq,
            String senderId,
            String clientMsgId,
            MessageType type,
            String body,
            boolean unreadable,
            Instant createdAt,
            MessageStored.Media media,
            Long targetSeq,
            boolean deleted) {

        /** A message as sent: not a DELETE event, not deleted. */
        public Entry(
                long seq,
                String senderId,
                String clientMsgId,
                MessageType type,
                String body,
                boolean unreadable,
                Instant createdAt,
                MessageStored.Media media) {
            this(seq, senderId, clientMsgId, type, body, unreadable, createdAt, media, null, false);
        }

        /** Plaintext is never logged (database doc §3.4): the body shows by length only. */
        @Override
        public String toString() {
            String content;
            if (targetSeq != null) {
                content = "targetSeq=" + targetSeq;
            } else if (deleted) {
                content = "deleted";
            } else if (body == null) {
                content = "unreadable";
            } else {
                content = "body=" + body.length() + " chars";
            }
            return "Entry[seq=" + seq + ", senderId=" + senderId + ", clientMsgId=" + clientMsgId + ", type=" + type
                    + ", " + content + "]";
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

    /**
     * Story 3.1 shares this with sync: one unreadable body never hides the rest. Story 4.4: a DELETE event and a
     * tombstone have no body; the cipher is not asked, and they are not unreadable.
     */
    static Entry read(BodyCipher cipher, Message m) {
        if (m.hasNoBody()) {
            boolean event = m.type() == MessageType.DELETE;
            return new Entry(
                    m.seq(),
                    m.senderId(),
                    m.clientMsgId(),
                    m.type(),
                    null,
                    false,
                    m.createdAt(),
                    null,
                    event ? m.targetSeq() : null,
                    !event);
        }
        String body = null;
        try {
            body = cipher.open(m.conversationId(), m.bodyEnc(), m.keyVersion());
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
