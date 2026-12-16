package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MediaObjects;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

/**
 * Story 4.4: a sender deletes their own TEXT or IMAGE message for everyone, within {@link #WINDOW} of sending it. The
 * message becomes a tombstone and a DELETE event takes the next seq, in one transaction ({@link
 * MessageRepository#deleteForEveryone}). Deleting a message that is already deleted is a no-op, so a retry or a lost
 * race succeeds without writing anything.
 *
 * <p>Order of the checks: an outsider, an unknown or malformed id, an unknown seq, and a seq from before the caller
 * joined all get the same NOT_FOUND (security doc §1, database doc §3.6); then only the sender may go on (FORBIDDEN);
 * then an already deleted message succeeds, even past the hour; then the type and the window (CONFLICT).
 *
 * <p>Once the transaction has committed, a deleted image's objects leave the store, best effort: a store failure is
 * logged and the delete still succeeds; the orphan media sweep (story 5.3) removes what is left.
 *
 * <p>Batch 2: the committed DELETE event is published as a {@link MessageStored}, like a sent message, so fan-out
 * pushes it to every online device of every member. It has no {@code senderDeviceId}: the request comes over REST,
 * which names no device, so none of the deleter's devices is skipped as the origin. A failed publish never fails the
 * delete (SendMessageService's rule): the event is stored, and sync brings it to every device.
 */
@Service
public class DeleteMessageService {

    /** "Not older than 1 h": a message exactly one hour old can still be deleted. */
    public static final Duration WINDOW = Duration.ofHours(1);

    private static final Logger log = LoggerFactory.getLogger(DeleteMessageService.class);

    private final MessageRepository messages;
    private final ConversationMembers members;
    private final MediaObjects mediaObjects;
    private final MessagePublisher publisher;
    private final Clock clock;

    @Autowired
    DeleteMessageService(
            MessageRepository messages,
            ConversationMembers members,
            MediaObjects mediaObjects,
            MessagePublisher publisher) {
        this(messages, members, mediaObjects, publisher, Clock.systemUTC());
    }

    DeleteMessageService(
            MessageRepository messages,
            ConversationMembers members,
            MediaObjects mediaObjects,
            MessagePublisher publisher,
            Clock clock) {
        this.messages = messages;
        this.members = members;
        this.mediaObjects = mediaObjects;
        this.publisher = publisher;
        this.clock = clock;
    }

    public void deleteForEveryone(String me, String rawConversationId, long seq) {
        if (rawConversationId == null || !ObjectId.isValid(rawConversationId)) {
            throw ConversationRuleException.notFound();
        }
        // The canonical form messages are stored under, whatever case the caller used.
        var conversationId = new ObjectId(rawConversationId).toHexString();
        // The fan-out and history rule: a member sees only seqs after their join point, so an earlier seq is NOT_FOUND
        // like a missing one, and FORBIDDEN cannot tell them it exists.
        if (!members.recipientsOf(conversationId, seq).contains(me)) {
            throw ConversationRuleException.notFound();
        }
        var message = messages.find(conversationId, seq).orElseThrow(ConversationRuleException::notFound);
        if (!message.senderId().equals(me)) {
            throw ConversationRuleException.forbidden("Only the sender can delete a message for everyone.");
        }
        if (message.deletedAt() != null) {
            return;
        }
        switch (message.type()) {
            case TEXT, IMAGE -> {}
            case SYSTEM, DELETE ->
                throw ConversationRuleException.conflict("Only text and image messages can be deleted.");
        }
        // Mongo keeps milliseconds, as for a send.
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        if (now.isAfter(message.createdAt().plus(WINDOW))) {
            throw ConversationRuleException.conflict(
                    "A message can be deleted for everyone only within 1 hour of sending it.");
        }
        var result = messages.deleteForEveryone(conversationId, seq, me, now);
        switch (result.outcome()) {
            case DELETED -> {
                publish(conversationId, seq, me, now, result.eventSeq());
                discardMedia(result.mediaKey());
            }
            case ALREADY_DELETED -> {}
            // Removed from the conversation between the check above and the write.
            case NOT_MEMBER -> throw ConversationRuleException.notFound();
            case EVENT_KEY_TAKEN ->
                throw ConversationRuleException.conflict(
                        "This message cannot be deleted for everyone: its delete key is already taken.");
            case BUSY ->
                throw ConversationRuleException.unavailable("The message could not be deleted right now; try again.");
        }
    }

    /** The event exactly as the repository stored it: no body, no key version, no device. */
    private void publish(String conversationId, long targetSeq, String me, Instant at, long eventSeq) {
        try {
            publisher.publish(new MessageStored(
                    conversationId,
                    eventSeq,
                    me,
                    null,
                    MessageSender.RESERVED_CLIENT_MSG_ID_PREFIX + targetSeq,
                    MessageType.DELETE.name(),
                    null,
                    0,
                    at,
                    null,
                    targetSeq));
        } catch (RuntimeException e) {
            log.warn(
                    "publish failed: conversationId={} seq={} cause={}",
                    conversationId,
                    eventSeq,
                    e.getClass().getSimpleName());
        }
    }

    /** After the commit, never inside the transaction: a slow store must not hold it, nor a failed one undo it. */
    private void discardMedia(String key) {
        if (key == null) {
            return;
        }
        try {
            mediaObjects.discard(key);
        } catch (RuntimeException e) {
            // No key and no user id: the key names the conversation, and the sweep finds the object without them.
            log.warn("Discarding a deleted image failed: cause={}", e.getClass().getSimpleName());
        }
    }
}
