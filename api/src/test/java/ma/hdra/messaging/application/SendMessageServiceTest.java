package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.Message;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/** Story 2.1: a stored message is published once; retries and publish failures never change the ack. */
class SendMessageServiceTest {

    static final String CONVERSATION = new ObjectId().toHexString();

    final FakeMessages messages = new FakeMessages();
    final List<MessageStored> published = new ArrayList<>();
    MessagePublisher publisher = published::add;

    final BodyCipher cipher = new BodyCipher() {
        @Override
        public Sealed seal(String conversationId, String plaintext) {
            return new Sealed(new byte[] {1, 2, 3}, 1);
        }

        @Override
        public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
            throw new UnsupportedOperationException();
        }
    };

    SendMessageService service() {
        return new SendMessageService(messages, cipher, publisher);
    }

    @Test
    void publishesTheStoredMessageWithItsCiphertextOnly() {
        var ack = (Result.Ack) service().send("amina", "phone", CONVERSATION, "m-1", "salam");

        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.conversationId()).isEqualTo(CONVERSATION);
            assertThat(event.seq()).isEqualTo(ack.seq());
            assertThat(event.senderId()).isEqualTo("amina");
            assertThat(event.senderDeviceId()).isEqualTo("phone");
            assertThat(event.clientMsgId()).isEqualTo("m-1");
            assertThat(event.messageType()).isEqualTo("TEXT");
            assertThat(event.bodyEnc()).containsExactly(1, 2, 3);
            assertThat(event.keyVersion()).isEqualTo(1);
            assertThat(event.createdAt()).isEqualTo(ack.serverTs());
        });
    }

    @Test
    void aRetryAnsweredFromTheStoreIsNotPublishedAgain() {
        messages.existing = Optional.of(new Result.Ack(7, Instant.EPOCH));

        service().send("amina", "phone", CONVERSATION, "m-1", "salam");

        assertThat(published).isEmpty();
    }

    @Test
    void aRetryThatLostTheInsertRaceIsNotPublishedAgain() {
        // The insert hit the duplicate key and answered with the original message's ack (another seq).
        messages.insertAnswer = new Result.Ack(3, Instant.EPOCH);

        service().send("amina", "phone", CONVERSATION, "m-1", "salam");

        assertThat(published).isEmpty();
    }

    @Test
    void aFailedPublishStillReturnsTheAck() {
        publisher = event -> {
            throw new IllegalStateException("kafka down");
        };

        assertThat(service().send("amina", "phone", CONVERSATION, "m-1", "salam"))
                .isInstanceOf(Result.Ack.class);
    }

    @Test
    void aRejectedSendIsNotPublished() {
        messages.member = false;

        service().send("stranger", "phone", CONVERSATION, "m-1", "salam");

        assertThat(published).isEmpty();
    }

    static final class FakeMessages implements MessageRepository {
        Optional<Result.Ack> existing = Optional.empty();
        Result.Ack insertAnswer;
        boolean member = true;
        long lastSeq;

        @Override
        public Optional<Result.Ack> findAck(String conversationId, String senderId, String clientMsgId) {
            return existing;
        }

        @Override
        public OptionalLong nextSeq(String conversationId, String senderId, Instant now) {
            return member ? OptionalLong.of(++lastSeq) : OptionalLong.empty();
        }

        @Override
        public Result.Ack insert(Message message) {
            return insertAnswer != null ? insertAnswer : new Result.Ack(message.seq(), message.createdAt());
        }

        @Override
        public List<Message> findPage(String conversationId, long afterSeq, long beforeSeq, int limit) {
            return List.of();
        }

        @Override
        public List<Message> findAfter(String conversationId, long afterSeq, int limit) {
            return List.of();
        }
    }
}
