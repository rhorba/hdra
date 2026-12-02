package ma.hdra.messaging.application;

import java.time.Instant;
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
}
