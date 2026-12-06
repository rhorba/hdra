package ma.hdra.messaging.adapter.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import com.mongodb.client.model.InsertOneOptions;
import java.util.Date;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.domain.Conversation;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Database doc §2 and §4: members stored before story 1.5 get joinedSeq 0, so they keep the history they had. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class M005BackfillJoinedSeqIT {

    @Autowired
    MongoTemplate mongo;

    final M005BackfillJoinedSeq migration = new M005BackfillJoinedSeq();

    @BeforeEach
    void emptyConversations() {
        mongo.getCollection("conversations").deleteMany(new Document());
    }

    @Test
    void aMemberStoredBeforeJoinedSeqReadsAsZero() {
        var id = insertGroup(member("amina"), member("youssef"));

        var conversation = mongo.findById(id, Conversation.class);

        assertThat(conversation.member("amina").orElseThrow().joinedSeq()).isZero();
    }

    @Test
    void aConversationStoredBeforeMembersVersionReadsAsZero() {
        var id = insertGroup(member("amina"), member("youssef"));

        assertThat(mongo.findById(id, Conversation.class).membersVersion()).isZero();
    }

    @Test
    void givesEveryMemberWithoutJoinedSeqZero() {
        var first = insertGroup(member("amina"), member("youssef"));
        var second = insertGroup(member("salma"), member("karim"), member("amina"));

        migration.apply(mongo);

        for (var id : List.of(first, second)) {
            assertThat(members(id))
                    .allSatisfy(m -> assertThat(m.get("joinedSeq", Number.class).longValue())
                            .as(m.getString("userId"))
                            .isZero());
        }
    }

    @Test
    void keepsAJoinedSeqThatIsAlreadySet() {
        var id = insertGroup(member("amina"), member("youssef").append("joinedSeq", 7L));

        migration.apply(mongo);

        assertThat(member(id, "youssef").getLong("joinedSeq")).isEqualTo(7L);
        assertThat(member(id, "amina").get("joinedSeq", Number.class).longValue())
                .isZero();
    }

    @Test
    void keepsOtherFieldsOnTheMember() {
        var id = insertGroup(member("amina").append("lastReadSeq", 4L), member("youssef"));

        migration.apply(mongo);

        assertThat(member(id, "amina").getLong("lastReadSeq")).isEqualTo(4L);
    }

    @Test
    void runningItTwiceChangesNothingMore() {
        var id = insertGroup(member("amina"), member("youssef").append("joinedSeq", 7L));
        migration.apply(mongo);
        var once = members(id);

        migration.apply(mongo);

        assertThat(members(id)).isEqualTo(once);
    }

    private ObjectId insertGroup(Document... members) {
        var doc = new Document("type", "GROUP")
                .append("title", "Family")
                .append("members", List.of(members))
                .append("lastSeq", 12L)
                .append("updatedAt", new Date());
        // Pre-1.5 data: M006 now refuses members without joinedSeq, so the old shape is written past the validator.
        mongo.getCollection("conversations").insertOne(doc, new InsertOneOptions().bypassDocumentValidation(true));
        return doc.getObjectId("_id");
    }

    private static Document member(String userId) {
        return new Document("userId", userId).append("role", "MEMBER").append("joinedAt", new Date());
    }

    private List<Document> members(ObjectId id) {
        return mongo.getCollection("conversations")
                .find(new Document("_id", id))
                .first()
                .getList("members", Document.class);
    }

    private Document member(ObjectId id, String userId) {
        return members(id).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow();
    }
}
