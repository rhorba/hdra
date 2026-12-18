package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.stream.IntStream;
import ma.hdra.TestcontainersConfiguration;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

/**
 * Story 1.1, database doc §2 and §4: the schema itself refuses data that would break ordering, dedupe or the DIRECT
 * invariant, whatever the application code does. Migrations ran at context startup (MigrationRunner).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SchemaIntegrityIT {

    static final String VALIDATION_FAILED = "Document failed validation";

    @Autowired
    MongoTemplate mongo;

    @BeforeEach
    void emptyCollections() {
        // deleteMany, not drop: dropping would also drop the validators and indexes under test.
        for (var c : List.of("messages", "conversations", "devices", "conversationKeys")) {
            mongo.getCollection(c).deleteMany(new Document());
        }
    }

    // --- messages -------------------------------------------------------------------------------------------------

    @Test
    void acceptsAWellFormedMessage() {
        assertThatCode(() -> insertMessage("c1", 1, "amina", "m-1")).doesNotThrowAnyException();
    }

    @Test
    void rejectsASecondMessageWithTheSameSeqInAConversation() {
        insertMessage("c1", 42, "amina", "m-1");

        assertThatThrownBy(() -> insertMessage("c1", 42, "youssef", "m-2")).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void allowsTheSameSeqInDifferentConversations() {
        insertMessage("c1", 1, "amina", "m-1");

        assertThatCode(() -> insertMessage("c2", 1, "amina", "m-2")).doesNotThrowAnyException();
    }

    @Test
    void rejectsARetriedClientMsgIdFromTheSameSenderInAConversation() {
        insertMessage("c1", 1, "amina", "m-1");

        assertThatThrownBy(() -> insertMessage("c1", 2, "amina", "m-1")).isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void allowsTheSameClientMsgIdFromAnotherSender() {
        insertMessage("c1", 1, "amina", "m-1");

        assertThatCode(() -> insertMessage("c1", 2, "youssef", "m-1")).doesNotThrowAnyException();
    }

    @Test
    void rejectsAMessageWithoutARequiredField() {
        var noCreatedAt = message("c1", 1, "amina", "m-1");
        noCreatedAt.remove("createdAt");

        assertThatThrownBy(() -> mongo.insert(noCreatedAt, "messages")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsASeqBelowOne() {
        assertThatThrownBy(() -> insertMessage("c1", 0, "amina", "m-1")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAnUnknownMessageType() {
        var video = message("c1", 1, "amina", "m-1").append("type", "VIDEO");

        assertThatThrownBy(() -> mongo.insert(video, "messages")).hasMessageContaining(VALIDATION_FAILED);
    }

    // --- messages: media (M008, story 4.1) -------------------------------------------------------------------------

    @Test
    void theMediaValidatorRanAtStartup() {
        assertThat(mongo.getCollection("migrations")
                        .find(new Document("_id", "008-messages-validator-media"))
                        .first())
                .isNotNull();
    }

    @Test
    void aTextMessageStillNeedsNoMedia() {
        assertThatCode(() -> insertMessage("c1", 1, "amina", "m-1")).doesNotThrowAnyException();
    }

    @Test
    void acceptsAnImageMessageWithWellFormedMedia() {
        assertThatCode(() -> mongo.insert(image(media()), "messages")).doesNotThrowAnyException();
        assertThatCode(() -> mongo.insert(
                        image(media().append("thumbKey", "media/c1/x-thumb").append("status", "READY"))
                                .append("seq", 2L)
                                .append("clientMsgId", "m-2"),
                        "messages"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsMediaMissingARequiredField() {
        for (var field : List.of("key", "mime", "size", "w", "h", "status")) {
            var media = media();
            media.remove(field);

            assertThatThrownBy(() -> mongo.insert(image(media), "messages"))
                    .as(field)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    @Test
    void rejectsMediaWithABadValue() {
        var bad = List.of(
                media().append("mime", "image/gif"),
                media().append("size", 0L),
                media().append("size", "10"),
                media().append("w", 0),
                media().append("h", -1),
                media().append("w", 1.5),
                media().append("key", 7),
                media().append("thumbKey", 7),
                media().append("status", "DONE"));
        for (var media : bad) {
            assertThatThrownBy(() -> mongo.insert(image(media), "messages"))
                    .as("%s", media)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    @Test
    void rejectsMediaThatIsNotAnObject() {
        var image = message("c1", 1, "amina", "m-1").append("type", "IMAGE").append("media", "media/c1/x");

        assertThatThrownBy(() -> mongo.insert(image, "messages")).hasMessageContaining(VALIDATION_FAILED);
    }

    // --- messages: delete for everyone (M010, story 4.4) -----------------------------------------------------------

    @Test
    void acceptsADeleteEventAndATombstone() {
        var event = new Document("conversationId", "c1")
                .append("seq", 2L)
                .append("senderId", "amina")
                .append("clientMsgId", "delete:1")
                .append("type", "DELETE")
                .append("targetSeq", 1L)
                .append("createdAt", new Date());
        var tombstone = message("c1", 1, "amina", "m-1").append("deletedAt", new Date());
        tombstone.remove("bodyEnc");
        tombstone.remove("keyVersion");

        assertThatCode(() -> mongo.insert(tombstone, "messages")).doesNotThrowAnyException();
        assertThatCode(() -> mongo.insert(event, "messages")).doesNotThrowAnyException();
    }

    @Test
    void rejectsABadTargetSeqOrDeletedAt() {
        for (var bad : List.of(
                message("c1", 1, "amina", "m-1").append("targetSeq", 0L),
                message("c1", 1, "amina", "m-1").append("targetSeq", "1"),
                message("c1", 1, "amina", "m-1").append("deletedAt", "yesterday"))) {
            assertThatThrownBy(() -> mongo.insert(bad, "messages"))
                    .as("%s", bad)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    // --- conversations --------------------------------------------------------------------------------------------

    @Test
    void acceptsADirectConversationWithTwoMembers() {
        assertThatCode(() -> mongo.insert(direct("amina|youssef", "amina", "youssef"), "conversations"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsADirectConversationWithAThirdMember() {
        assertThatThrownBy(() -> mongo.insert(direct("a|b|c", "a", "b", "c"), "conversations"))
                .hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAddingAThirdMemberToADirectConversationByUpdate() {
        var conversation = mongo.insert(direct("amina|youssef", "amina", "youssef"), "conversations");

        assertThatThrownBy(() -> mongo.updateFirst(
                        Query.query(Criteria.where("_id").is(conversation.get("_id"))),
                        new Update().push("members", member("intruder")),
                        "conversations"))
                .hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsADirectConversationWithoutADirectKey() {
        var noKey = direct("amina|youssef", "amina", "youssef");
        noKey.remove("directKey");

        assertThatThrownBy(() -> mongo.insert(noKey, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsASecondDirectConversationForTheSamePair() {
        mongo.insert(direct("amina|youssef", "amina", "youssef"), "conversations");

        assertThatThrownBy(() -> mongo.insert(direct("amina|youssef", "youssef", "amina"), "conversations"))
                .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void allowsManyGroupsWithoutADirectKey() {
        mongo.insert(group(3), "conversations");

        assertThatCode(() -> mongo.insert(group(3), "conversations")).doesNotThrowAnyException();
    }

    @Test
    void acceptsAGroupOf256Members() {
        assertThatCode(() -> mongo.insert(group(256), "conversations")).doesNotThrowAnyException();
    }

    @Test
    void rejectsAGroupOf257Members() {
        assertThatThrownBy(() -> mongo.insert(group(257), "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAnUnknownConversationType() {
        var channel = group(3).append("type", "CHANNEL");

        assertThatThrownBy(() -> mongo.insert(channel, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAMemberWithoutJoinedSeq() {
        // Absent would read as 0 and show the member the whole history (M006).
        var conversation = group(3);
        conversation.getList("members", Document.class).getFirst().remove("joinedSeq");

        assertThatThrownBy(() -> mongo.insert(conversation, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsPushingAMemberWithoutJoinedSeq() {
        var conversation = mongo.insert(group(3), "conversations");
        var noCutoff = member("karim");
        noCutoff.remove("joinedSeq");

        assertThatThrownBy(() -> mongo.updateFirst(
                        Query.query(Criteria.where("_id").is(conversation.get("_id"))),
                        new Update().push("members", noCutoff),
                        "conversations"))
                .hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void acceptsAMemberWithAJoinedSeq() {
        var conversation = group(3);
        conversation.getList("members", Document.class).getFirst().append("joinedSeq", 7L);

        assertThatCode(() -> mongo.insert(conversation, "conversations")).doesNotThrowAnyException();
    }

    @Test
    void rejectsANegativeJoinedSeq() {
        var conversation = group(3);
        conversation.getList("members", Document.class).getFirst().append("joinedSeq", -1L);

        assertThatThrownBy(() -> mongo.insert(conversation, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAJoinedSeqThatIsNotANumber() {
        var conversation = group(3);
        conversation.getList("members", Document.class).getFirst().append("joinedSeq", "7");

        assertThatThrownBy(() -> mongo.insert(conversation, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    // --- conversations: AI summary opt-in (M012, story 5.2) ----------------------------------------------------------

    @Test
    void theSummaryValidatorRanAtStartup() {
        assertThat(mongo.getCollection("migrations")
                        .find(new Document("_id", "012-conversations-validator-summary"))
                        .first())
                .isNotNull();
    }

    @Test
    void summaryEnabledIsOptionalAndBoolean() {
        // Absent on every conversation from before story 5.2: it reads as false.
        assertThatCode(() -> mongo.insert(group(3), "conversations")).doesNotThrowAnyException();
        assertThatCode(() -> mongo.insert(group(3).append("summaryEnabled", true), "conversations"))
                .doesNotThrowAnyException();
        assertThatCode(() -> mongo.insert(group(3).append("summaryEnabled", false), "conversations"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsASummaryEnabledThatIsNotABoolean() {
        for (Object bad : List.of("true", 1, 1L)) {
            var conversation = group(3).append("summaryEnabled", bad);

            assertThatThrownBy(() -> mongo.insert(conversation, "conversations"))
                    .as("%s", bad)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    @Test
    void theSummaryValidatorStillRefusesAMemberWithoutJoinedSeq() {
        var conversation = group(3).append("summaryEnabled", true);
        conversation.getList("members", Document.class).getFirst().remove("joinedSeq");

        assertThatThrownBy(() -> mongo.insert(conversation, "conversations")).hasMessageContaining(VALIDATION_FAILED);
    }

    // --- conversationKeys (M009, story 4.2) -------------------------------------------------------------------------

    @Test
    void acceptsAWellFormedConversationKey() {
        assertThatCode(() -> mongo.insert(conversationKey(), "conversationKeys"))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsAConversationKeyMissingARequiredField() {
        for (var field : List.of("conversationId", "version", "wrappedDataKey", "kekId", "createdAt")) {
            var key = conversationKey();
            key.remove(field);

            assertThatThrownBy(() -> mongo.insert(key, "conversationKeys"))
                    .as(field)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    @Test
    void rejectsAConversationKeyWithABadValue() {
        var bad = List.of(
                conversationKey().append("version", 1),
                conversationKey().append("version", 0L),
                conversationKey().append("version", "2"),
                conversationKey().append("wrappedDataKey", "AAEC"),
                conversationKey().append("conversationId", "c1"),
                conversationKey().append("conversationId", 7),
                conversationKey().append("kekId", 7),
                conversationKey().append("createdAt", "2026-12-13"));
        for (var key : bad) {
            assertThatThrownBy(() -> mongo.insert(key, "conversationKeys"))
                    .as("%s", key)
                    .hasMessageContaining(VALIDATION_FAILED);
        }
    }

    @Test
    void rejectsASecondConversationKeyWithTheSameVersion() {
        var first = mongo.insert(conversationKey(), "conversationKeys");
        var again = conversationKey().append("conversationId", first.get("conversationId"));

        assertThatThrownBy(() -> mongo.insert(again, "conversationKeys")).isInstanceOf(DuplicateKeyException.class);
    }

    // --- indexes --------------------------------------------------------------------------------------------------

    @Test
    void createsEveryIndexFromTheDatabaseDoc() {
        assertThat(indexNames("messages"))
                .contains(
                        "conversationId_seq_unique", "conversationId_senderId_clientMsgId_unique", "deletedAt_partial");
        assertThat(indexNames("conversations")).contains("members.userId_updatedAt", "directKey_unique_sparse");
        assertThat(indexNames("devices")).contains("userId");
        assertThat(indexNames("conversationKeys")).contains("conversationId_version_unique", "kekId");
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private void insertMessage(String conversationId, long seq, String senderId, String clientMsgId) {
        mongo.insert(message(conversationId, seq, senderId, clientMsgId), "messages");
    }

    private static Document message(String conversationId, long seq, String senderId, String clientMsgId) {
        return new Document("conversationId", conversationId)
                .append("seq", seq)
                .append("senderId", senderId)
                .append("senderDeviceId", "d-" + senderId)
                .append("clientMsgId", clientMsgId)
                .append("type", "TEXT")
                .append("bodyEnc", new byte[] {1, 2, 3})
                .append("keyVersion", 1)
                .append("createdAt", new Date());
    }

    private static Document conversationKey() {
        return new Document("conversationId", new ObjectId())
                .append("version", 2)
                .append("wrappedDataKey", new byte[] {1, 2, 3})
                .append("kekId", "0123456789abcdef")
                .append("createdAt", new Date());
    }

    private static Document image(Document media) {
        return message("c1", 1, "amina", "m-1").append("type", "IMAGE").append("media", media);
    }

    private static Document media() {
        return new Document("key", "media/c1/0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60")
                .append("mime", "image/png")
                .append("size", 2048L)
                .append("w", 640)
                .append("h", 480)
                .append("status", "PENDING");
    }

    private static Document direct(String directKey, String... userIds) {
        return new Document("type", "DIRECT")
                .append("directKey", directKey)
                .append(
                        "members",
                        List.of(userIds).stream().map(SchemaIntegrityIT::member).toList())
                .append("lastSeq", 0L)
                .append("updatedAt", new Date());
    }

    private static Document group(int size) {
        var members = new ArrayList<Document>();
        IntStream.range(0, size).forEach(i -> members.add(member("user-" + i)));
        return new Document("type", "GROUP")
                .append("title", "Family")
                .append("members", members)
                .append("lastSeq", 0L)
                .append("updatedAt", new Date());
    }

    private static Document member(String userId) {
        return new Document("userId", userId)
                .append("role", "MEMBER")
                .append("joinedAt", new Date())
                .append("joinedSeq", 0L)
                .append("lastDeliveredSeq", 0L)
                .append("lastReadSeq", 0L);
    }

    private List<String> indexNames(String collection) {
        var names = new ArrayList<String>();
        mongo.getCollection(collection).listIndexes().forEach(i -> names.add(i.getString("name")));
        return names;
    }
}
