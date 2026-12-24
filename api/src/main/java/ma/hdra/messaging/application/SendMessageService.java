package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.regex.Pattern;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MediaObjects;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageMedia;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Validate → dedupe → seal → {@code $inc} seq with membership → insert → publish → ack. The dedupe lookup comes before
 * the increment so a plain retry does not burn a seq; a retry racing the first insert can still leave a gap, which is
 * legal (database doc §3.5). Only a fresh insert is published (story 2.1), and a failed publish never costs the ack.
 *
 * <p>Story 4.1, IMAGE: after the dedupe, an explicit membership check comes before the store is asked about the object,
 * so an outsider gets NOT_MEMBER whether the object exists or not and cannot use sends to probe the store. The seq
 * increment still checks membership too, for a member removed in between.
 */
@Service
class SendMessageService implements MessageSender {

    private static final Logger log = LoggerFactory.getLogger(SendMessageService.class);
    private static final Pattern MEDIA_ID = Pattern.compile(MEDIA_ID_PATTERN);

    private final MessageRepository messages;
    private final BodyCipher cipher;
    private final MessagePublisher publisher;
    private final ConversationMembers members;
    private final MediaObjects mediaObjects;
    private final Clock clock = Clock.systemUTC();

    SendMessageService(
            MessageRepository messages,
            BodyCipher cipher,
            MessagePublisher publisher,
            ConversationMembers members,
            MediaObjects mediaObjects) {
        this.messages = messages;
        this.cipher = cipher;
        this.publisher = publisher;
        this.members = members;
        this.mediaObjects = mediaObjects;
    }

    @Override
    public Result send(
            String senderId, String senderDeviceId, String rawConversationId, String clientMsgId, Content content) {
        if (!isText(clientMsgId, MAX_CLIENT_MSG_ID_CHARS)
                || clientMsgId.startsWith(RESERVED_CLIENT_MSG_ID_PREFIX)
                || senderDeviceId == null
                || !isValid(content)) {
            return new Result.Rejected(Reason.INVALID);
        }
        if (rawConversationId == null || !ObjectId.isValid(rawConversationId)) {
            return new Result.Rejected(Reason.NOT_MEMBER);
        }
        // One canonical form (lower-case hex, as the stored ObjectId reads back) for every use, above all the AAD:
        // an upper-case id would otherwise seal a body that no reader could open.
        var conversationId = new ObjectId(rawConversationId).toHexString();
        var original = messages.findAck(conversationId, senderId, clientMsgId);
        if (original.isPresent()) {
            return original.get();
        }
        String body;
        MessageMedia media = null;
        switch (content) {
            case Content.Text text -> body = text.body();
            case Content.Image image -> {
                if (!members.membersOf(conversationId).contains(senderId)) {
                    return new Result.Rejected(Reason.NOT_MEMBER);
                }
                var attached = mediaObjects.verify(conversationId, image.mediaId());
                if (attached.isEmpty()) {
                    return new Result.Rejected(Reason.INVALID);
                }
                // Type and size as the store holds them; only the dimensions are the client's (until story 4.1's
                // thumbnail job measures them).
                media = new MessageMedia(
                        attached.get().key(),
                        attached.get().mime(),
                        attached.get().size(),
                        image.w(),
                        image.h(),
                        null,
                        MessageMedia.Status.PENDING);
                body = ""; // no captions: the body is the sealed empty string, under the same AAD as any other
            }
        }
        var sealed = cipher.seal(conversationId, body);
        // Mongo keeps milliseconds; truncating here makes a retry's ack identical to the first one.
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var next = messages.nextSeq(conversationId, senderId, now);
        if (next.isEmpty()) {
            return new Result.Rejected(Reason.NOT_MEMBER);
        }
        var message = new Message(
                conversationId,
                next.get().seq(),
                senderId,
                senderDeviceId,
                clientMsgId,
                media == null ? MessageType.TEXT : MessageType.IMAGE,
                sealed.bodyEnc(),
                sealed.keyVersion(),
                now,
                media);
        var ack = messages.insert(message);
        // Another seq means the insert lost a race to the original, which was published by its own send.
        if (ack.seq() == message.seq()) {
            publish(message, next.get().members());
        }
        return ack;
    }

    private void publish(Message m, List<String> recipients) {
        try {
            publisher.publish(new MessageStored(
                    m.conversationId(),
                    m.seq(),
                    m.senderId(),
                    m.senderDeviceId(),
                    m.clientMsgId(),
                    m.type().name(),
                    m.bodyEnc(),
                    m.keyVersion(),
                    m.createdAt(),
                    m.media() == null ? null : m.media().toWire(),
                    null,
                    recipients));
        } catch (RuntimeException e) {
            log.warn(
                    "publish failed: conversationId={} seq={} cause={}",
                    m.conversationId(),
                    m.seq(),
                    e.getClass().getSimpleName());
        }
    }

    private static boolean isValid(Content content) {
        return switch (content) {
            case null -> false;
            case Content.Text text -> isText(text.body(), MAX_BODY_CHARS);
            case Content.Image image ->
                image.mediaId() != null
                        && MEDIA_ID.matcher(image.mediaId()).matches()
                        && isSide(image.w())
                        && isSide(image.h());
        };
    }

    private static boolean isSide(int pixels) {
        return pixels >= 1 && pixels <= MAX_IMAGE_SIDE;
    }

    private static boolean isText(String value, int maxChars) {
        return value != null && !value.isBlank() && value.length() <= maxChars;
    }
}
