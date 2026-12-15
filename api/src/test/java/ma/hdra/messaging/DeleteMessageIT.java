package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.mongodb.ClientSessionOptions;
import com.mongodb.MongoWriteException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.media.application.MediaStore;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.DeleteMessageService;
import ma.hdra.messaging.application.MessageRepository;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Story 4.4: deleting a message for everyone writes the tombstone, the seq claim and the DELETE event in one Mongo
 * transaction (Testcontainers' Mongo is a single-node replica set, as compose's is), or none of them.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class DeleteMessageIT {

    static final AtomicInteger RUN = new AtomicInteger();

    @Autowired
    MockMvc mvc;

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    DeleteMessageService deletes;

    @Autowired
    MessageRepository repository;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    MediaStore store;

    // Fresh users per test: each has their own write budget (story 4.3).
    String amina;
    String youssef;
    String stranger;
    String family;

    @BeforeEach
    void familyGroup() {
        var run = "del" + RUN.incrementAndGet() + "-";
        amina = run + "amina";
        youssef = run + "youssef";
        stranger = run + "stranger";
        KnownUsers.register(mongo, amina, youssef, run + "salma", stranger);
        family = conversations
                .createGroup(amina, "Family", List.of(youssef, run + "salma"))
                .id();
    }

    // --- the happy path ---------------------------------------------------------------------------------------------

    @Test
    void theTombstoneAndTheDeleteEventAreWrittenTogetherUnderTheNextSeq() throws Exception {
        send(amina, "m-1", "oops");
        send(youssef, "m-2", "what?");

        deleteMessage(amina, family, 1).andExpect(status().isNoContent());

        var tombstone = message(1);
        assertThat(tombstone.get("deletedAt")).isInstanceOf(Date.class);
        assertThat(tombstone).doesNotContainKeys("bodyEnc", "keyVersion", "media");
        assertThat(tombstone.getString("type")).isEqualTo("TEXT");
        assertThat(tombstone.getString("clientMsgId")).isEqualTo("m-1");

        var event = message(3);
        assertThat(event.getString("type")).isEqualTo("DELETE");
        assertThat(event.getString("senderId")).isEqualTo(amina);
        assertThat(event.getLong("targetSeq")).isEqualTo(1L);
        assertThat(event.getString("clientMsgId")).isEqualTo("delete:1");
        assertThat(event.get("createdAt")).isEqualTo(tombstone.get("deletedAt"));
        assertThat(event).doesNotContainKeys("bodyEnc", "keyVersion", "media", "senderDeviceId");

        assertThat(lastSeq()).isEqualTo(3L);
        assertThat(conversation().getDate("updatedAt")).isEqualTo(event.getDate("createdAt"));
        // The other message is untouched.
        assertThat(message(2)).doesNotContainKey("deletedAt").containsKey("bodyEnc");
    }

    @Test
    void anImageLosesItsMediaToo() throws Exception {
        send(amina, "m-1", "will be an image");
        mongo.getCollection("messages")
                .updateOne(
                        messageFilter(1),
                        new Document(
                                "$set",
                                new Document("type", "IMAGE")
                                        .append(
                                                "media",
                                                new Document("key", "media/" + family + "/x")
                                                        .append("mime", "image/png")
                                                        .append("size", 10L)
                                                        .append("w", 1)
                                                        .append("h", 1)
                                                        .append("status", "READY"))));

        deleteMessage(amina, family, 1).andExpect(status().isNoContent());

        assertThat(message(1)).containsKey("deletedAt").doesNotContainKeys("bodyEnc", "media");
        assertThat(message(2).getString("type")).isEqualTo("DELETE");
    }

    @Test
    void anUpperCaseIdDeletesInTheSameConversation() throws Exception {
        send(amina, "m-1", "oops");

        deleteMessage(amina, family.toUpperCase(), 1).andExpect(status().isNoContent());

        assertThat(message(2).getString("type")).isEqualTo("DELETE");
    }

    // --- repeats and races ------------------------------------------------------------------------------------------

    @Test
    void aRepeatedDeleteAnswers204AndWritesNothing() throws Exception {
        send(amina, "m-1", "oops");
        deleteMessage(amina, family, 1).andExpect(status().isNoContent());
        var tombstone = message(1);

        deleteMessage(amina, family, 1).andExpect(status().isNoContent());

        assertThat(lastSeq()).isEqualTo(2L);
        assertThat(message(1)).isEqualTo(tombstone);
        assertThat(deleteEvents()).isEqualTo(1);
    }

    @Test
    void concurrentDeletesOfOneMessageProduceExactlyOneEvent() throws Exception {
        int messages = 5;
        int racers = 8;
        for (int i = 1; i <= messages; i++) {
            send(amina, "m-" + i, "message " + i);
        }

        try (var pool = Executors.newFixedThreadPool(racers)) {
            for (long seq = 1; seq <= messages; seq++) {
                var start = new CountDownLatch(1);
                var results = new ArrayList<Future<Void>>();
                long target = seq;
                for (int r = 0; r < racers; r++) {
                    results.add(pool.submit((Callable<Void>) () -> {
                        start.await();
                        deletes.deleteForEveryone(amina, family, target);
                        return null;
                    }));
                }
                start.countDown();
                for (var result : results) {
                    result.get(); // every racer succeeds: the losers find it already deleted
                }
            }
        }

        assertThat(deleteEvents()).isEqualTo(messages);
        assertThat(lastSeq()).isEqualTo(2L * messages);
        for (long seq = 1; seq <= messages; seq++) {
            assertThat(message(seq)).containsKey("deletedAt");
            assertThat(mongo.getCollection("messages")
                            .countDocuments(new Document("conversationId", new ObjectId(family))
                                    .append("type", "DELETE")
                                    .append("targetSeq", seq)))
                    .as("events for seq %d", seq)
                    .isEqualTo(1L);
        }
    }

    // --- atomicity --------------------------------------------------------------------------------------------------

    @Test
    void whenTheEventInsertFailsTheTombstoneAndTheSeqClaimRollBack() {
        send(amina, "m-1", "keep me");
        var before = message(1);
        // A message already sits at the seq the event will claim: the unique {conversationId, seq} index refuses the
        // event insert, which is the last write of the transaction.
        mongo.getCollection("messages")
                .insertOne(new Document("conversationId", new ObjectId(family))
                        .append("seq", 2L)
                        .append("senderId", youssef)
                        .append("clientMsgId", "squatter")
                        .append("type", "TEXT")
                        .append("bodyEnc", new Binary(new byte[] {1}))
                        .append("keyVersion", 1)
                        .append("createdAt", new Date()));

        assertThatThrownBy(() -> deletes.deleteForEveryone(amina, family, 1))
                .isInstanceOf(MongoWriteException.class)
                .hasMessageContaining("conversationId_seq_unique");

        assertThat(message(1)).as("no tombstone").isEqualTo(before);
        assertThat(lastSeq()).as("no seq claimed").isEqualTo(1L);
        assertThat(deleteEvents()).isZero();
    }

    @Test
    void aLegacyClientMessageHoldingTheEventKeyIsAConflictAndEverythingRollsBack() throws Exception {
        send(amina, "m-1", "keep me");
        var before = message(1);
        // Stored before the prefix was reserved: amina's own message under the key the event for seq 1 needs. It sits
        // at seq 2, so lastSeq is 2 and the event would take seq 3.
        mongo.getCollection("messages")
                .insertOne(new Document("conversationId", new ObjectId(family))
                        .append("seq", 2L)
                        .append("senderId", amina)
                        .append("senderDeviceId", "phone")
                        .append("clientMsgId", "delete:1")
                        .append("type", "TEXT")
                        .append("bodyEnc", new Binary(new byte[] {1}))
                        .append("keyVersion", 1)
                        .append("createdAt", new Date()));
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)), new Document("$set", new Document("lastSeq", 2L)));

        deleteMessage(amina, family, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("This message cannot be deleted for everyone: its delete key is already taken."));

        assertThat(message(1)).as("no tombstone").isEqualTo(before);
        assertThat(lastSeq()).as("no seq claimed").isEqualTo(2L);
        assertThat(deleteEvents()).isZero();
    }

    @Test
    void aSendCanNeitherTakeNorBeAckedByTheEventKey() throws Exception {
        send(amina, "m-1", "oops");
        deleteMessage(amina, family, 1).andExpect(status().isNoContent()); // event delete:1 at seq 2

        // Before the prefix was reserved, findAck matched the event and acked this send with seq 2, storing nothing.
        for (var clientMsgId : List.of("delete:1", "delete:9")) {
            assertThat(sender.send(amina, "phone", family, clientMsgId, new Content.Text("sneaky")))
                    .as(clientMsgId)
                    .isEqualTo(new Result.Rejected(MessageSender.Reason.INVALID));
        }

        assertThat(lastSeq()).isEqualTo(2L);
        assertThat(mongo.getCollection("messages").countDocuments(new Document("conversationId", new ObjectId(family))))
                .isEqualTo(2L);
    }

    @Test
    void aTransactionThatKeepsConflictingAnswers503AndWritesNothing() throws Exception {
        send(amina, "m-1", "held");
        var before = message(1);
        // Another transaction holds an uncommitted write on the message: every attempt hits a WriteConflict.
        try (var holder = mongo.getMongoDatabaseFactory()
                .getSession(ClientSessionOptions.builder().build())) {
            holder.startTransaction();
            mongo.getCollection("messages")
                    .updateOne(
                            holder, messageFilter(1), new Document("$set", new Document("senderDeviceId", "laptop")));

            deleteMessage(amina, family, 1)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.detail").value("The message could not be deleted right now; try again."));

            holder.abortTransaction();
        }

        assertThat(message(1)).isEqualTo(before);
        assertNothingWritten(1);
        // Nothing stuck: once the other transaction is gone, the same delete goes through.
        deleteMessage(amina, family, 1).andExpect(status().isNoContent());
    }

    // --- story 4.4 review: a deleted image leaves the store ------------------------------------------------------

    @Test
    void aDeletedImageAndItsThumbnailLeaveTheStoreAndCanNoLongerBeViewed() throws Exception {
        var mediaId = UUID.randomUUID().toString();
        var key = "media/" + family + "/" + mediaId;
        // Filler bytes: the thumbnail job cannot decode them, so it never writes a thumbnail of its own.
        store.put(key, new byte[] {1, 2, 3}, "image/png");
        store.put(key + "-thumb", new byte[] {4, 5, 6}, "image/jpeg");
        assertThat(sender.send(amina, "phone", family, "i-1", new Content.Image(mediaId, 10, 10)))
                .isInstanceOf(Result.Ack.class);
        mvc.perform(get("/api/v1/media/{c}/{m}", family, mediaId).with(as(youssef)))
                .andExpect(status().isOk());

        deleteMessage(amina, family, 1).andExpect(status().isNoContent());

        assertThat(store.head(key)).isEmpty();
        assertThat(store.head(key + "-thumb")).isEmpty();
        for (var variant : List.of("full", "thumb")) {
            mvc.perform(get("/api/v1/media/{c}/{m}", family, mediaId)
                            .param("variant", variant)
                            .with(as(youssef)))
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.detail").value("Media not found."));
        }
    }

    @Test
    void aSenderRemovedBetweenTheCheckAndTheWriteLeavesNoTombstone() {
        send(youssef, "m-1", "keep me");
        var before = message(1);
        // The race the service cannot see: its membership check passed, then the sender left. The seq claim inside
        // the transaction refuses them after the tombstone was written, and the abort takes the tombstone back.
        conversations.changeMembers(youssef, family, List.of(), List.of(youssef));

        assertThat(repository.deleteForEveryone(
                        family, 1, youssef, Instant.now().truncatedTo(ChronoUnit.MILLIS)))
                .isEqualTo(MessageRepository.DeleteResult.of(MessageRepository.DeleteOutcome.NOT_MEMBER));

        assertThat(message(1)).as("no tombstone").isEqualTo(before);
        assertThat(lastSeq()).isEqualTo(1L);
        assertThat(deleteEvents()).isZero();
    }

    // --- refusals ---------------------------------------------------------------------------------------------------

    @Test
    void anotherMemberIsForbiddenAndNothingIsWritten() throws Exception {
        send(amina, "m-1", "mine");

        deleteMessage(youssef, family, 1)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.detail").value("Only the sender can delete a message for everyone."));

        assertNothingWritten(1);
    }

    @Test
    void aMemberWhoJoinedAfterTheMessageGetsTheSameNotFoundAsForAMissingSeq() throws Exception {
        send(amina, "m-1", "before karim");
        var karim = amina.replace("amina", "karim");
        KnownUsers.register(mongo, karim);
        conversations.changeMembers(amina, family, List.of(karim), List.of()); // joinedSeq 1
        send(karim, "m-2", "karim is here");

        var preJoin = deleteMessage(karim, family, 1)
                .andExpect(status().isNotFound())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var missing = deleteMessage(karim, family, 99)
                .andExpect(status().isNotFound())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(withoutInstance(preJoin)).isEqualTo(withoutInstance(missing)).contains("Conversation not found.");
        assertNothingWritten(2);
    }

    @Test
    void outsidersUnknownIdsAndUnknownSeqsGetTheSameNotFound() throws Exception {
        send(amina, "m-1", "family only");
        var bodies = new ArrayList<String>();

        for (var attempt : List.of(
                deleteMessage(stranger, family, 1),
                deleteMessage(amina, new ObjectId().toHexString(), 1),
                deleteMessage(amina, "not-an-id", 1),
                deleteMessage(amina, family, 99),
                deleteMessage(amina, family, 0))) {
            var response = attempt.andExpect(status().isNotFound()).andReturn().getResponse();
            bodies.add(response.getContentAsString().replaceAll("\"instance\":\"[^\"]*\",?", ""));
        }

        assertThat(bodies).allSatisfy(body -> assertThat(body).contains("Conversation not found."));
        assertThat(bodies).containsOnly(bodies.getFirst());
        assertNothingWritten(1);
    }

    @Test
    void aMessageOlderThanAnHourIsAConflict() throws Exception {
        send(amina, "m-1", "old news");
        var old = Instant.now().minus(61, ChronoUnit.MINUTES);
        mongo.getCollection("messages")
                .updateOne(messageFilter(1), new Document("$set", new Document("createdAt", Date.from(old))));

        deleteMessage(amina, family, 1)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail")
                        .value("A message can be deleted for everyone only within 1 hour of sending it."));

        assertNothingWritten(1);
    }

    @Test
    void systemAndDeleteMessagesAreAConflict() throws Exception {
        send(amina, "m-1", "will be a system message");
        mongo.getCollection("messages")
                .updateOne(messageFilter(1), new Document("$set", new Document("type", "SYSTEM")));
        send(amina, "m-2", "oops");
        deleteMessage(amina, family, 2).andExpect(status().isNoContent()); // seq 3 is its DELETE event

        for (long seq : new long[] {1, 3}) {
            deleteMessage(amina, family, seq)
                    .andExpect(status().isConflict())
                    .andExpect(jsonPath("$.detail").value("Only text and image messages can be deleted."));
        }
        assertThat(lastSeq()).isEqualTo(3L);
        assertThat(message(1)).doesNotContainKey("deletedAt");
        assertThat(message(3)).doesNotContainKey("deletedAt");
    }

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(delete("/api/v1/conversations/{id}/messages/{seq}", family, 1))
                .andExpect(status().isUnauthorized());
    }

    // --- batch 2: what history shows (sync: DeleteFanoutIT) ------------------------------------------------------

    @Test
    void historyHidesTheEventAndShowsTheTombstoneAsDeletedWithNoBody() throws Exception {
        send(amina, "m-1", "oops");
        send(amina, "m-2", "still here");
        deleteMessage(amina, family, 1).andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/conversations/{id}/messages", family).with(as(youssef)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].seq").value(2))
                .andExpect(jsonPath("$.messages[0].body").value("still here"))
                .andExpect(jsonPath("$.messages[0].deleted").value(false))
                .andExpect(jsonPath("$.messages[0].targetSeq").doesNotExist())
                .andExpect(jsonPath("$.messages[1].seq").value(1))
                .andExpect(jsonPath("$.messages[1].type").value("TEXT"))
                .andExpect(jsonPath("$.messages[1].deleted").value(true))
                .andExpect(jsonPath("$.messages[1].unreadable").value(false))
                .andExpect(jsonPath("$.messages[1].body").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.messages[1].media").doesNotExist())
                .andExpect(jsonPath("$.nextBeforeSeq").isEmpty());
    }

    @Test
    void hiddenEventsNeverShortenAHistoryPage() throws Exception {
        send(amina, "m-1", "one");
        send(amina, "m-2", "two");
        send(amina, "m-3", "three");
        deleteMessage(amina, family, 1).andExpect(status().isNoContent()); // event at 4
        deleteMessage(amina, family, 2).andExpect(status().isNoContent()); // event at 5

        // Newest first, the two events are the top of the range: the page still holds two messages.
        mvc.perform(get("/api/v1/conversations/{id}/messages", family)
                        .param("limit", "2")
                        .with(as(youssef)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(2))
                .andExpect(jsonPath("$.messages[0].seq").value(3))
                .andExpect(jsonPath("$.messages[1].seq").value(2))
                .andExpect(jsonPath("$.messages[1].deleted").value(true))
                .andExpect(jsonPath("$.nextBeforeSeq").value(2));
        mvc.perform(get("/api/v1/conversations/{id}/messages", family)
                        .param("limit", "2")
                        .param("beforeSeq", "2")
                        .with(as(youssef)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages.length()").value(1))
                .andExpect(jsonPath("$.messages[0].seq").value(1))
                .andExpect(jsonPath("$.messages[0].deleted").value(true))
                .andExpect(jsonPath("$.nextBeforeSeq").isEmpty());
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private ResultActions deleteMessage(String userId, String conversationId, long seq) throws Exception {
        return mvc.perform(delete("/api/v1/conversations/{id}/messages/{seq}", conversationId, seq)
                .with(as(userId)));
    }

    private void send(String senderId, String clientMsgId, String body) {
        assertThat(sender.send(senderId, "phone", family, clientMsgId, new Content.Text(body)))
                .isInstanceOf(Result.Ack.class);
    }

    private static String withoutInstance(String body) {
        return body.replaceAll("\"instance\":\"[^\"]*\",?", "");
    }

    private void assertNothingWritten(long lastSeq) {
        assertThat(lastSeq()).isEqualTo(lastSeq);
        assertThat(deleteEvents()).isZero();
        assertThat(message(1)).doesNotContainKey("deletedAt").containsKey("bodyEnc");
    }

    private Document messageFilter(long seq) {
        return new Document("conversationId", new ObjectId(family)).append("seq", seq);
    }

    private Document message(long seq) {
        return mongo.getCollection("messages").find(messageFilter(seq)).first();
    }

    private long deleteEvents() {
        return mongo.getCollection("messages")
                .countDocuments(new Document("conversationId", new ObjectId(family)).append("type", "DELETE"));
    }

    private Document conversation() {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(family)))
                .first();
    }

    private long lastSeq() {
        return conversation().get("lastSeq", Number.class).longValue();
    }
}
