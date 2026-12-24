package ma.hdra.messaging.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.MessageSender.Result.Ack;
import ma.hdra.messaging.domain.Message;

public interface MessageRepository {

    /** The ack of a message this sender already stored under this {@code clientMsgId}. */
    Optional<Ack> findAck(String conversationId, String senderId, String clientMsgId);

    /**
     * {@code $inc lastSeq} on the conversation, matched only if the sender is a member: the seq and the membership
     * check are one atomic step (database doc §3.1, security doc §1). Empty when the sender is not a member.
     * Durable only together with the {@link #insert} that follows it (database doc §3.2).
     */
    Optional<NextSeq> nextSeq(String conversationId, String senderId, Instant now);

    /** A seq and, read by the same atomic step, the user ids of everyone who may see that message (story 6.6). */
    record NextSeq(long seq, List<String> members) {}

    /** Inserts with majority write concern; a duplicate {@code clientMsgId} returns the original message's ack. */
    Ack insert(Message message);

    /**
     * At most {@code limit} messages with {@code afterSeq < seq < beforeSeq}, highest seq first. Seq may have gaps
     * (database doc §3.5): a page is whatever exists in the range, never "the next N numbers".
     *
     * <p>Story 4.4: DELETE events are left out, in the query itself, so a page is still {@code limit} long when there
     * are that many other messages in the range; history never shows the events, only the tombstones they made.
     */
    List<Message> findPage(String conversationId, long afterSeq, long beforeSeq, int limit);

    /** Story 3.1: at most {@code limit} messages with {@code seq > afterSeq}, lowest seq first (sync reads forward). */
    List<Message> findAfter(String conversationId, long afterSeq, int limit);

    /**
     * Story 4.1: the message's media becomes READY with the measured size and thumbnail key, only while it is PENDING.
     *
     * @return true if it changed; false for a replay (already READY or FAILED) or no such image message
     */
    boolean completeMedia(String conversationId, long seq, int w, int h, String thumbKey);

    /** Story 4.1: the message's media becomes FAILED, only while it is PENDING. */
    boolean failMedia(String conversationId, long seq);

    /** Story 4.4: the message with this seq, if there is one. */
    Optional<Message> find(String conversationId, long seq);

    /**
     * Story 4.4, in one transaction: tombstone {@code senderId}'s TEXT or IMAGE message {@code targetSeq} (set
     * {@code deletedAt}, drop the body and media), claim the next seq with {@code $inc lastSeq} matched on membership as
     * {@link #nextSeq} does, and insert the DELETE event under that seq. All of it or none of it is written.
     */
    DeleteResult deleteForEveryone(String conversationId, long targetSeq, String senderId, Instant now);

    /**
     * {@code mediaKey}: the store key the deleted IMAGE pointed at, read from the message inside the transaction before
     * the tombstone dropped it. Set only for DELETED, and only when the message had media. {@code eventSeq}: the seq
     * the DELETE event was stored under, for DELETED only (0 otherwise); the rest of the event is what the caller
     * passed in, and {@link DeleteMessageService} publishes it.
     */
    record DeleteResult(DeleteOutcome outcome, String mediaKey, long eventSeq) {

        public static DeleteResult of(DeleteOutcome outcome) {
            return new DeleteResult(outcome, null, 0);
        }
    }

    enum DeleteOutcome {
        /** The tombstone and the event were written. */
        DELETED,
        /** The message was already deleted, by an earlier request or one that won a race: nothing was written. */
        ALREADY_DELETED,
        /** The sender is no longer a member: nothing was written. */
        NOT_MEMBER,
        /**
         * The event's dedupe key is held by a message the sender stored before the prefix was reserved: nothing was
         * written.
         */
        EVENT_KEY_TAKEN,
        /** The transaction kept conflicting with concurrent writes and gave up: nothing was written; try again. */
        BUSY
    }
}
