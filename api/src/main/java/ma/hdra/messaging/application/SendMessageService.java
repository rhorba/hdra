package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Validate → dedupe → seal → {@code $inc} seq with membership → insert → publish → ack. The dedupe lookup comes before
 * the increment so a plain retry does not burn a seq; a retry racing the first insert can still leave a gap, which is
 * legal (database doc §3.5). Only a fresh insert is published (story 2.1), and a failed publish never costs the ack.
 */
@Service
class SendMessageService implements MessageSender {

    private static final Logger log = LoggerFactory.getLogger(SendMessageService.class);

    private final MessageRepository messages;
    private final BodyCipher cipher;
    private final MessagePublisher publisher;
    private final Clock clock = Clock.systemUTC();

    SendMessageService(MessageRepository messages, BodyCipher cipher, MessagePublisher publisher) {
        this.messages = messages;
        this.cipher = cipher;
        this.publisher = publisher;
    }

    @Override
    public Result send(
            String senderId, String senderDeviceId, String rawConversationId, String clientMsgId, String body) {
        if (!isText(clientMsgId, MAX_CLIENT_MSG_ID_CHARS) || !isText(body, MAX_BODY_CHARS) || senderDeviceId == null) {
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
        var sealed = cipher.seal(conversationId, body);
        // Mongo keeps milliseconds; truncating here makes a retry's ack identical to the first one.
        var now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        var seq = messages.nextSeq(conversationId, senderId, now);
        if (seq.isEmpty()) {
            return new Result.Rejected(Reason.NOT_MEMBER);
        }
        var message = new Message(
                conversationId,
                seq.getAsLong(),
                senderId,
                senderDeviceId,
                clientMsgId,
                MessageType.TEXT,
                sealed.bodyEnc(),
                sealed.keyVersion(),
                now);
        var ack = messages.insert(message);
        // Another seq means the insert lost a race to the original, which was published by its own send.
        if (ack.seq() == message.seq()) {
            publish(message);
        }
        return ack;
    }

    private void publish(Message m) {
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
                    m.createdAt()));
        } catch (RuntimeException e) {
            log.warn(
                    "publish failed: conversationId={} seq={} cause={}",
                    m.conversationId(),
                    m.seq(),
                    e.getClass().getSimpleName());
        }
    }

    private static boolean isText(String value, int maxChars) {
        return value != null && !value.isBlank() && value.length() <= maxChars;
    }
}
