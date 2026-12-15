package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MediaObjects;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.ConversationRuleException.Kind;
import ma.hdra.messaging.application.MessageRepository.DeleteOutcome;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/**
 * Story 4.4: only the sender deletes a message for everyone, only a TEXT or IMAGE message, and only within an hour of
 * sending it; a repeat changes nothing; outsiders and unknown seqs get the same 404 as everywhere else.
 */
class DeleteMessageServiceTest {

    static final String CONVERSATION = new ObjectId().toHexString();
    static final Instant SENT = Instant.parse("2026-12-14T10:00:00Z");

    static final String KEY = "media/" + CONVERSATION + "/0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";

    final FakeMessages messages = new FakeMessages();
    List<String> members = List.of("amina", "youssef");
    /** Members who joined at seq 7 or later: fan-out and history never showed them message 7. */
    List<String> joinedAfter = List.of();

    Instant now = SENT.plus(Duration.ofMinutes(5));
    final List<String> discarded = new ArrayList<>();
    RuntimeException storeFailure;
    final List<MessageStored> published = new ArrayList<>();
    RuntimeException publishFailure;

    final MessagePublisher publisher = event -> {
        published.add(event);
        if (publishFailure != null) {
            throw publishFailure;
        }
    };

    final ConversationMembers conversationMembers = (conversationId, seq) -> members.stream()
            .filter(m -> seq == Long.MAX_VALUE || !joinedAfter.contains(m))
            .toList();

    final MediaObjects media = new MediaObjects() {
        @Override
        public Optional<Attached> verify(String conversationId, String mediaId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void discard(String key) {
            discarded.add(key);
            if (storeFailure != null) {
                throw storeFailure;
            }
        }
    };

    DeleteMessageService service() {
        return new DeleteMessageService(
                messages, conversationMembers, media, publisher, Clock.fixed(now, ZoneOffset.UTC));
    }

    @Test
    void theSenderDeletesTheirTextMessage() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));

        service().deleteForEveryone("amina", CONVERSATION, 7);

        assertThat(messages.deletes).containsExactly(CONVERSATION + "/7/amina@" + now);
    }

    @Test
    void theSenderDeletesTheirImageMessage() {
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));

        service().deleteForEveryone("amina", CONVERSATION, 7);

        assertThat(messages.deletes).hasSize(1);
    }

    @Test
    void anUpperCaseIdIsTheSameConversation() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));

        service().deleteForEveryone("amina", CONVERSATION.toUpperCase(), 7);

        assertThat(messages.deletes).containsExactly(CONVERSATION + "/7/amina@" + now);
    }

    @Test
    void exactlyOneHourAfterSendingIsStillInTime() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        now = SENT.plus(Duration.ofHours(1));

        service().deleteForEveryone("amina", CONVERSATION, 7);

        assertThat(messages.deletes).hasSize(1);
    }

    @Test
    void justOverOneHourIsTooLate() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        now = SENT.plus(Duration.ofHours(1)).plusMillis(1);

        assertRefused(Kind.CONFLICT, "within 1 hour");
    }

    @Test
    void anotherMemberIsForbidden() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));

        assertThatThrownBy(() -> service().deleteForEveryone("youssef", CONVERSATION, 7))
                .isInstanceOfSatisfying(
                        ConversationRuleException.class,
                        e -> assertThat(e.kind()).isEqualTo(Kind.FORBIDDEN));
        assertThat(messages.deletes).isEmpty();
    }

    @Test
    void systemAndDeleteMessagesCannotBeDeleted() {
        for (var type : List.of(MessageType.SYSTEM, MessageType.DELETE)) {
            messages.stored = Optional.of(message(type, "amina", SENT, null));

            assertRefused(Kind.CONFLICT, "Only text and image messages");
        }
    }

    @Test
    void anAlreadyDeletedMessageIsANoOpEvenAfterTheHour() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, SENT.plusSeconds(60)));
        now = SENT.plus(Duration.ofDays(2));

        assertThatCode(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .doesNotThrowAnyException();
        assertThat(messages.deletes).isEmpty();
    }

    @Test
    void aRaceLostToAnotherDeleteIsNotAnError() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        messages.outcome = DeleteOutcome.ALREADY_DELETED;

        assertThatCode(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .doesNotThrowAnyException();
    }

    // --- story 4.4 review: the image leaves the store ----------------------------------------------------------------

    @Test
    void aDeletedImageIsDiscardedFromTheStoreAfterTheTransaction() {
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));
        messages.mediaKey = KEY;

        service().deleteForEveryone("amina", CONVERSATION, 7);

        assertThat(messages.deletes).hasSize(1);
        assertThat(discarded).containsExactly(KEY);
    }

    @Test
    void nothingIsDiscardedForTextARepeatOrAFailedDelete() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        service().deleteForEveryone("amina", CONVERSATION, 7);

        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));
        messages.mediaKey = KEY; // what the repository would know, but did not write
        for (var outcome : List.of(
                DeleteOutcome.ALREADY_DELETED,
                DeleteOutcome.NOT_MEMBER,
                DeleteOutcome.EVENT_KEY_TAKEN,
                DeleteOutcome.BUSY)) {
            messages.outcome = outcome;
            try {
                service().deleteForEveryone("amina", CONVERSATION, 7);
            } catch (ConversationRuleException expected) {
                // the refusal itself is covered elsewhere
            }
        }
        messages.outcome = DeleteOutcome.DELETED;
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT.minus(Duration.ofHours(2)), null));
        assertRefused(Kind.CONFLICT, "within 1 hour");

        assertThat(discarded).isEmpty();
    }

    @Test
    void aStoreFailureNeverFailsTheDelete() {
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));
        messages.mediaKey = KEY;
        storeFailure = new IllegalStateException("store down");

        assertThatCode(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .doesNotThrowAnyException();
        assertThat(discarded).containsExactly(KEY);
    }

    // --- story 4.4 review: late joiners and a busy store ----------------------------------------------------------

    @Test
    void aMemberWhoJoinedAfterTheMessageGetsNotFoundNotForbidden() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        members = List.of("amina", "youssef", "karim");
        joinedAfter = List.of("karim");

        assertNotFound("karim", CONVERSATION);
        assertThat(messages.deletes).isEmpty();
    }

    @Test
    void aTransactionThatKeepsConflictingIsUnavailable() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        messages.outcome = DeleteOutcome.BUSY;

        assertThatThrownBy(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .isInstanceOfSatisfying(ConversationRuleException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.UNAVAILABLE);
                    assertThat(e.getMessage()).isEqualTo("The message could not be deleted right now; try again.");
                });
    }

    @Test
    void anEventKeyAlreadyTakenByAnOldClientMessageIsAConflict() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        messages.outcome = DeleteOutcome.EVENT_KEY_TAKEN;

        assertThatThrownBy(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .isInstanceOfSatisfying(ConversationRuleException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.CONFLICT);
                    assertThat(e.getMessage()).contains("cannot be deleted");
                });
    }

    @Test
    void aSenderRemovedBeforeTheWriteGetsNotFound() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        messages.outcome = DeleteOutcome.NOT_MEMBER;

        assertRefused(Kind.NOT_FOUND, "Conversation not found.");
    }

    @Test
    void outsidersMalformedIdsAndUnknownSeqsGetTheSameNotFound() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        assertNotFound("stranger", CONVERSATION);
        assertNotFound("amina", "not-an-id");
        assertNotFound("amina", null);

        messages.stored = Optional.empty();
        assertNotFound("amina", CONVERSATION);

        members = List.of(); // unknown conversation: ConversationMembers answers empty
        assertNotFound("amina", new ObjectId().toHexString());
        assertThat(messages.deletes).isEmpty();
    }

    // --- story 4.4 batch 2: the DELETE event goes out like a stored message ------------------------------------------

    @Test
    void aCommittedDeleteIsPublishedAsADeleteEventWithNoBodyAndNoDevice() {
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));
        messages.mediaKey = KEY;

        service().deleteForEveryone("amina", CONVERSATION, 7);

        // The REST call has no device: every device of the deleter gets the frame, none is skipped as the origin.
        assertThat(published)
                .containsExactly(new MessageStored(
                        CONVERSATION, 9, "amina", null, "delete:7", "DELETE", null, 0, now, null, 7L));
    }

    @Test
    void nothingIsPublishedForARepeatARefusalOrAFailedDelete() {
        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, SENT.plusSeconds(1)));
        service().deleteForEveryone("amina", CONVERSATION, 7);

        messages.stored = Optional.of(message(MessageType.TEXT, "amina", SENT, null));
        for (var outcome : List.of(
                DeleteOutcome.ALREADY_DELETED,
                DeleteOutcome.NOT_MEMBER,
                DeleteOutcome.EVENT_KEY_TAKEN,
                DeleteOutcome.BUSY)) {
            messages.outcome = outcome;
            try {
                service().deleteForEveryone("amina", CONVERSATION, 7);
            } catch (ConversationRuleException expected) {
                // the refusal itself is covered elsewhere
            }
        }
        messages.outcome = DeleteOutcome.DELETED;
        assertNotFound("youssef", "not-an-id");
        assertThatThrownBy(() -> service().deleteForEveryone("youssef", CONVERSATION, 7))
                .isInstanceOf(ConversationRuleException.class);

        assertThat(published).isEmpty();
    }

    @Test
    void aFailedPublishNeverFailsTheDeleteAndTheImageIsStillDiscarded() {
        messages.stored = Optional.of(message(MessageType.IMAGE, "amina", SENT, null));
        messages.mediaKey = KEY;
        publishFailure = new IllegalStateException("kafka down");

        assertThatCode(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .doesNotThrowAnyException();
        assertThat(published).hasSize(1);
        assertThat(discarded).containsExactly(KEY);
    }

    private void assertNotFound(String me, String conversationId) {
        assertThatThrownBy(() -> service().deleteForEveryone(me, conversationId, 7))
                .isInstanceOfSatisfying(ConversationRuleException.class, e -> {
                    assertThat(e.kind()).isEqualTo(Kind.NOT_FOUND);
                    assertThat(e.getMessage()).isEqualTo("Conversation not found.");
                });
    }

    private void assertRefused(Kind kind, String why) {
        var before = messages.deletes.size();
        assertThatThrownBy(() -> service().deleteForEveryone("amina", CONVERSATION, 7))
                .isInstanceOfSatisfying(ConversationRuleException.class, e -> {
                    assertThat(e.kind()).isEqualTo(kind);
                    assertThat(e.getMessage()).contains(why);
                });
        if (kind != Kind.NOT_FOUND) {
            assertThat(messages.deletes).hasSize(before);
        }
    }

    private static Message message(MessageType type, String senderId, Instant createdAt, Instant deletedAt) {
        return new Message(
                CONVERSATION,
                7,
                senderId,
                "phone",
                "m-7",
                type,
                new byte[] {1, 2, 3},
                1,
                createdAt,
                null,
                null,
                deletedAt);
    }

    static final class FakeMessages implements MessageRepository {
        Optional<Message> stored = Optional.empty();
        DeleteOutcome outcome = DeleteOutcome.DELETED;
        String mediaKey;
        long eventSeq = 9;
        final List<String> deletes = new ArrayList<>();

        @Override
        public Optional<Message> find(String conversationId, long seq) {
            return stored.filter(m -> m.conversationId().equals(conversationId) && m.seq() == seq);
        }

        @Override
        public DeleteResult deleteForEveryone(String conversationId, long targetSeq, String senderId, Instant at) {
            deletes.add(conversationId + "/" + targetSeq + "/" + senderId + "@" + at);
            return outcome == DeleteOutcome.DELETED
                    ? new DeleteResult(outcome, mediaKey, eventSeq)
                    : DeleteResult.of(outcome);
        }

        @Override
        public Optional<Result.Ack> findAck(String conversationId, String senderId, String clientMsgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public OptionalLong nextSeq(String conversationId, String senderId, Instant at) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Result.Ack insert(Message message) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Message> findPage(String conversationId, long afterSeq, long beforeSeq, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Message> findAfter(String conversationId, long afterSeq, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean completeMedia(String conversationId, long seq, int w, int h, String thumbKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean failMedia(String conversationId, long seq) {
            throw new UnsupportedOperationException();
        }
    }
}
