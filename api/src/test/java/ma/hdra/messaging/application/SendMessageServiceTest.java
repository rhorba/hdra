package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MediaObjects;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Reason;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageMedia;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/**
 * Story 2.1: a stored message is published once; retries and publish failures never change the ack. Story 4.1: IMAGE
 * sends check membership before the store is asked anything, and take the type and size from the store.
 */
class SendMessageServiceTest {

    static final String CONVERSATION = new ObjectId().toHexString();
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";
    static final String KEY = "media/" + CONVERSATION + "/" + MEDIA_ID;

    final FakeMessages messages = new FakeMessages();
    final List<MessageStored> published = new ArrayList<>();
    MessagePublisher publisher = published::add;
    final List<String> sealedPlaintexts = new ArrayList<>();
    List<String> members = List.of("amina", "youssef");
    final ConversationMembers conversationMembers = (conversationId, seq) -> members;
    final List<String> verified = new ArrayList<>();
    Optional<MediaObjects.Attached> stored = Optional.of(new MediaObjects.Attached(KEY, "image/png", 2048));
    /** What the store answers {@link MediaObjects#verify}; sends never discard. */
    interface Verify {
        Optional<MediaObjects.Attached> verify(String conversationId, String mediaId);
    }

    Verify media = (conversationId, mediaId) -> {
        verified.add(conversationId + "/" + mediaId);
        return stored;
    };

    final BodyCipher cipher = new BodyCipher() {
        @Override
        public Sealed seal(String conversationId, String plaintext) {
            sealedPlaintexts.add(plaintext);
            return new Sealed(new byte[] {1, 2, 3}, 1);
        }

        @Override
        public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
            throw new UnsupportedOperationException();
        }
    };

    SendMessageService service() {
        var objects = new MediaObjects() {
            @Override
            public Optional<Attached> verify(String conversationId, String mediaId) {
                return media.verify(conversationId, mediaId);
            }

            @Override
            public void discard(String key) {
                throw new UnsupportedOperationException();
            }
        };
        return new SendMessageService(messages, cipher, publisher, conversationMembers, objects);
    }

    @Test
    void publishesTheStoredMessageWithItsCiphertextOnly() {
        var ack = (Result.Ack) service().send("amina", "phone", CONVERSATION, "m-1", new Content.Text("salam"));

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
            assertThat(event.recipients()).containsExactly("amina", "youssef"); // story 6.6
        });
    }

    /** Story 4.4: {@code delete:<seq>} is the DELETE event's key, so a client can neither take it nor be acked by it. */
    @Test
    void aClientMsgIdWithTheReservedDeletePrefixIsInvalidBeforeAnythingElse() {
        messages.existing = Optional.of(new Result.Ack(7, Instant.EPOCH)); // as if the DELETE event matched

        for (var reserved : List.of("delete:5", "delete:", "delete:anything")) {
            assertThat(service().send("amina", "phone", CONVERSATION, reserved, new Content.Text("salam")))
                    .as(reserved)
                    .isEqualTo(new Result.Rejected(Reason.INVALID));
        }
        assertThat(messages.nextSeqCalls).isZero();
        assertThat(messages.inserted).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void clientMsgIdsThatOnlyLookLikeTheReservedPrefixAreAccepted() {
        for (var allowed : List.of("deleted-5", "Delete:5", "m-delete:5", "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60")) {
            assertThat(service().send("amina", "phone", CONVERSATION, allowed, new Content.Text("salam")))
                    .as(allowed)
                    .isInstanceOf(Result.Ack.class);
        }
    }

    @Test
    void aRetryAnsweredFromTheStoreIsNotPublishedAgain() {
        messages.existing = Optional.of(new Result.Ack(7, Instant.EPOCH));

        service().send("amina", "phone", CONVERSATION, "m-1", new Content.Text("salam"));

        assertThat(published).isEmpty();
    }

    @Test
    void aRetryThatLostTheInsertRaceIsNotPublishedAgain() {
        // The insert hit the duplicate key and answered with the original message's ack (another seq).
        messages.insertAnswer = new Result.Ack(3, Instant.EPOCH);

        service().send("amina", "phone", CONVERSATION, "m-1", new Content.Text("salam"));

        assertThat(published).isEmpty();
    }

    @Test
    void aFailedPublishStillReturnsTheAck() {
        publisher = event -> {
            throw new IllegalStateException("kafka down");
        };

        assertThat(service().send("amina", "phone", CONVERSATION, "m-1", new Content.Text("salam")))
                .isInstanceOf(Result.Ack.class);
    }

    @Test
    void aRejectedSendIsNotPublished() {
        messages.member = false;

        service().send("stranger", "phone", CONVERSATION, "m-1", new Content.Text("salam"));

        assertThat(published).isEmpty();
    }

    @Test
    void aTextSendHasNoMedia() {
        service().send("amina", "phone", CONVERSATION, "m-1", new Content.Text("salam"));

        assertThat(messages.inserted).singleElement().satisfies(m -> {
            assertThat(m.type()).isEqualTo(MessageType.TEXT);
            assertThat(m.media()).isNull();
        });
        assertThat(published.getFirst().media()).isNull();
        assertThat(verified).isEmpty();
    }

    // --- story 4.1: IMAGE ----------------------------------------------------------------------------------------

    @Test
    void anImageIsStoredWithTheStoresTypeAndSizeAndTheClientsDimensionsAndAnEmptySealedBody() {
        var ack = service().send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 640, 480));

        assertThat(ack).isInstanceOf(Result.Ack.class);
        assertThat(sealedPlaintexts).containsExactly("");
        assertThat(messages.inserted).singleElement().satisfies(m -> {
            assertThat(m.type()).isEqualTo(MessageType.IMAGE);
            assertThat(m.bodyEnc()).containsExactly(1, 2, 3);
            assertThat(m.media())
                    .isEqualTo(new MessageMedia(KEY, "image/png", 2048, 640, 480, null, MessageMedia.Status.PENDING));
        });
        assertThat(published).singleElement().satisfies(event -> {
            assertThat(event.messageType()).isEqualTo("IMAGE");
            assertThat(event.media()).isEqualTo(new MessageStored.Media(MEDIA_ID, "image/png", 2048, 640, 480));
        });
    }

    @Test
    void theStoreIsAskedUnderTheCanonicalConversationId() {
        service().send("amina", "phone", CONVERSATION.toUpperCase(), "m-1", new Content.Image(MEDIA_ID, 1, 1));

        assertThat(verified).containsExactly(CONVERSATION + "/" + MEDIA_ID);
    }

    @Test
    void anImageTheStoreDoesNotVouchForIsInvalidAndNothingIsStored() {
        stored = Optional.empty();

        assertThat(service().send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                .isEqualTo(new Result.Rejected(Reason.INVALID));
        assertThat(messages.nextSeqCalls).isZero();
        assertThat(messages.inserted).isEmpty();
        assertThat(published).isEmpty();
    }

    @Test
    void aNonMemberIsRefusedBeforeTheStoreIsAskedWhetherTheObjectExistsOrNot() {
        members = List.of("youssef");
        for (var exists : List.of(true, false)) {
            stored = exists ? Optional.of(new MediaObjects.Attached(KEY, "image/png", 1)) : Optional.empty();

            assertThat(service().send("stranger", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                    .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
        }
        assertThat(verified).isEmpty();
        assertThat(messages.inserted).isEmpty();
    }

    @Test
    void aMalformedConversationIdIsNotMemberAndTheStoreIsNotAsked() {
        assertThat(service().send("amina", "phone", "nope", "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
        assertThat(verified).isEmpty();
    }

    @Test
    void aRetriedImageGetsTheOriginalAckWithoutAskingTheStore() {
        messages.existing = Optional.of(new Result.Ack(7, Instant.EPOCH));

        assertThat(service().send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                .isEqualTo(new Result.Ack(7, Instant.EPOCH));
        assertThat(verified).isEmpty();
        assertThat(messages.inserted).isEmpty();
    }

    @Test
    void aMemberRemovedBetweenTheCheckAndTheSeqIsStillRefused() {
        messages.member = false;

        assertThat(service().send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
        assertThat(messages.inserted).isEmpty();
    }

    @Test
    void aMalformedMediaIdOrDimensionIsInvalidBeforeAnythingElse() {
        var bad = new ArrayList<Content>();
        for (var id : List.of(
                MEDIA_ID.toUpperCase(),
                "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f6",
                "0b6e9a524f0e4f7e9a511b2c3d4e5f60",
                "../../etc/passwd",
                "")) {
            bad.add(new Content.Image(id, 1, 1));
        }
        bad.add(new Content.Image(null, 1, 1));
        bad.add(new Content.Image(MEDIA_ID, 0, 1));
        bad.add(new Content.Image(MEDIA_ID, 1, 0));
        bad.add(new Content.Image(MEDIA_ID, 16_385, 1));
        bad.add(new Content.Image(MEDIA_ID, 1, 16_385));
        bad.add(null);
        for (var content : bad) {
            assertThat(service().send("amina", "phone", CONVERSATION, "m-1", content))
                    .as("%s", content)
                    .isEqualTo(new Result.Rejected(Reason.INVALID));
        }
        assertThat(service().send("amina", "phone", CONVERSATION, "m-2", new Content.Image(MEDIA_ID, 16_384, 16_384)))
                .isInstanceOf(Result.Ack.class);
        assertThat(verified).hasSize(1);
    }

    @Test
    void aStoreFailureWhileCheckingTheImagePropagatesAndNothingIsStored() {
        media = (conversationId, mediaId) -> {
            throw new IllegalStateException("store down");
        };

        assertThatThrownBy(
                        () -> service().send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 1, 1)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(messages.nextSeqCalls).isZero();
        assertThat(messages.inserted).isEmpty();
    }

    @Test
    void contentNeverPrintsATextBody() {
        assertThat(new Content.Text("secret words").toString()).doesNotContain("secret words");
    }

    static final class FakeMessages implements MessageRepository {
        Optional<Result.Ack> existing = Optional.empty();
        Result.Ack insertAnswer;
        boolean member = true;
        long lastSeq;
        int nextSeqCalls;
        final List<Message> inserted = new ArrayList<>();

        @Override
        public Optional<Result.Ack> findAck(String conversationId, String senderId, String clientMsgId) {
            return existing;
        }

        @Override
        public Optional<NextSeq> nextSeq(String conversationId, String senderId, Instant now) {
            nextSeqCalls++;
            return member ? Optional.of(new NextSeq(++lastSeq, List.of("amina", "youssef"))) : Optional.empty();
        }

        @Override
        public Result.Ack insert(Message message) {
            inserted.add(message);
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

        @Override
        public boolean completeMedia(String conversationId, long seq, int w, int h, String thumbKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean failMedia(String conversationId, long seq) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Message> find(String conversationId, long seq) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DeleteResult deleteForEveryone(String conversationId, long targetSeq, String senderId, Instant now) {
            throw new UnsupportedOperationException();
        }
    }
}
