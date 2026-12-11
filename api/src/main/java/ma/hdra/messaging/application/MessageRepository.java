package ma.hdra.messaging.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import ma.hdra.messaging.MessageSender.Result.Ack;
import ma.hdra.messaging.domain.Message;

public interface MessageRepository {

    /** The ack of a message this sender already stored under this {@code clientMsgId}. */
    Optional<Ack> findAck(String conversationId, String senderId, String clientMsgId);

    /**
     * {@code $inc lastSeq} on the conversation, matched only if the sender is a member: the seq and the membership
     * check are one atomic step (database doc §3.1, security doc §1). Empty when the sender is not a member.
     */
    OptionalLong nextSeq(String conversationId, String senderId, Instant now);

    /** Inserts with majority write concern; a duplicate {@code clientMsgId} returns the original message's ack. */
    Ack insert(Message message);

    /**
     * At most {@code limit} messages with {@code afterSeq < seq < beforeSeq}, highest seq first. Seq may have gaps
     * (database doc §3.5): a page is whatever exists in the range, never "the next N numbers".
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
}
