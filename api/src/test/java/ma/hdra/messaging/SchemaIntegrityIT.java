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
        for (var c : List.of("messages", "conversations", "devices")) {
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

    // --- indexes --------------------------------------------------------------------------------------------------

    @Test
    void createsEveryIndexFromTheDatabaseDoc() {
        assertThat(indexNames("messages"))
                .contains(
                        "conversationId_seq_unique", "conversationId_senderId_clientMsgId_unique", "deletedAt_partial");
        assertThat(indexNames("conversations")).contains("members.userId_updatedAt", "directKey_unique_sparse");
        assertThat(indexNames("devices")).contains("userId");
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
