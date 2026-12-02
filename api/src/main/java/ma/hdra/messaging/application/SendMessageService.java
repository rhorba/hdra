package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Validate → dedupe → seal → {@code $inc} seq with membership → insert → ack. The dedupe lookup comes before the
 * increment so a plain retry does not burn a seq; a retry racing the first insert can still leave a gap, which is
 * legal (database doc §3.5).
 */
@Service
class SendMessageService implements MessageSender {

    private final MessageRepository messages;
    private final BodyCipher cipher;
    private final Clock clock = Clock.systemUTC();

    SendMessageService(MessageRepository messages, BodyCipher cipher) {
        this.messages = messages;
        this.cipher = cipher;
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
        return messages.insert(new Message(
                conversationId,
                seq.getAsLong(),
                senderId,
                senderDeviceId,
                clientMsgId,
                MessageType.TEXT,
                sealed.bodyEnc(),
                sealed.keyVersion(),
                now));
    }

    private static boolean isText(String value, int maxChars) {
        return value != null && !value.isBlank() && value.length() <= maxChars;
    }
}
