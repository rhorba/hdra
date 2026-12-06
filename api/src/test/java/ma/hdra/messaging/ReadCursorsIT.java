package ma.hdra.messaging;

import static ma.hdra.messaging.ReadCursors.Kind.DELIVERED;
import static ma.hdra.messaging.ReadCursors.Kind.READ;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.Date;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Story 2.2: receipt cursors move forward only, for members only, and never past the last message. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class ReadCursorsIT {

    @Autowired
    ReadCursors cursors;

    @Autowired
    MongoTemplate mongo;

    String chat;

    @BeforeEach
    void chatWithTenMessages() {
        mongo.getCollection("conversations").deleteMany(new Document());
        var id = new ObjectId();
        var updatedAt = new Date(1_000);
        mongo.getCollection("conversations")
                .insertOne(new Document("_id", id)
                        .append("type", "GROUP")
                        .append("title", "Family")
                        .append("members", List.of(member("amina", 0), member("youssef", 0), member("karim", 6)))
                        .append("lastSeq", 10L)
                        .append("membersVersion", 1L)
                        .append("updatedAt", updatedAt));
        chat = id.toHexString();
    }

    @Test
    void deliveredRaisesTheDeliveredCursorOnly() {
        assertThat(cursors.advance(chat, "youssef", 5, DELIVERED)).isTrue();

        assertThat(cursor("youssef", "lastDeliveredSeq")).isEqualTo(5L);
        assertThat(member("youssef").get("lastReadSeq")).isNull();
    }

    @Test
    void aLateDeliveredNeverLowersTheCursorAndIsNotAnAdvance() {
        cursors.advance(chat, "youssef", 5, DELIVERED);

        assertThat(cursors.advance(chat, "youssef", 3, DELIVERED)).isFalse();
        assertThat(cursors.advance(chat, "youssef", 5, DELIVERED)).isFalse();
        assertThat(cursor("youssef", "lastDeliveredSeq")).isEqualTo(5L);
    }

    @Test
    void readBelowDeliveredRaisesOnlyTheReadCursor() {
        cursors.advance(chat, "youssef", 5, DELIVERED);

        assertThat(cursors.advance(chat, "youssef", 4, READ)).isTrue();

        assertThat(cursor("youssef", "lastReadSeq")).isEqualTo(4L);
        assertThat(cursor("youssef", "lastDeliveredSeq")).isEqualTo(5L);
    }

    @Test
    void readImpliesDelivered() {
        cursors.advance(chat, "youssef", 5, DELIVERED);

        assertThat(cursors.advance(chat, "youssef", 7, READ)).isTrue();

        assertThat(cursor("youssef", "lastReadSeq")).isEqualTo(7L);
        assertThat(cursor("youssef", "lastDeliveredSeq")).isEqualTo(7L);
    }

    @Test
    void aLateReadIsNotAnAdvance() {
        cursors.advance(chat, "youssef", 7, READ);

        assertThat(cursors.advance(chat, "youssef", 6, READ)).isFalse();
        assertThat(cursors.advance(chat, "youssef", 7, DELIVERED)).isFalse();
        assertThat(cursor("youssef", "lastReadSeq")).isEqualTo(7L);
    }

    @Test
    void theLastMessageCanBeReadButNotOnePastIt() {
        assertThat(cursors.advance(chat, "youssef", 11, READ)).isFalse();
        assertThat(member("youssef").get("lastReadSeq")).isNull();

        assertThat(cursors.advance(chat, "youssef", 10, READ)).isTrue();
        assertThat(cursor("youssef", "lastReadSeq")).isEqualTo(10L);
    }

    @Test
    void aNonMemberOrABadIdOrSeqChangesNothing() {
        assertThat(cursors.advance(chat, "mallory", 5, READ)).isFalse();
        assertThat(cursors.advance(new ObjectId().toHexString(), "youssef", 5, READ))
                .isFalse();
        assertThat(cursors.advance("not-an-id", "youssef", 5, READ)).isFalse();
        assertThat(cursors.advance(null, "youssef", 5, READ)).isFalse();
        assertThat(cursors.advance(chat, "youssef", 0, READ)).isFalse();
        assertThat(cursors.advance(chat, "youssef", -1, DELIVERED)).isFalse();

        var stored = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(chat)))
                .first();
        assertThat(stored.getList("members", Document.class))
                .allSatisfy(m -> assertThat(m).doesNotContainKeys("lastReadSeq", "lastDeliveredSeq"));
    }

    @Test
    void onlyTheCallersCursorMovesAndOtherFieldsAreKept() {
        cursors.advance(chat, "karim", 8, READ);

        assertThat(cursor("karim", "lastReadSeq")).isEqualTo(8L);
        assertThat(cursor("karim", "joinedSeq")).isEqualTo(6L);
        assertThat(member("karim").getString("role")).isEqualTo("MEMBER");
        assertThat(member("amina")).doesNotContainKeys("lastReadSeq", "lastDeliveredSeq");
        assertThat(member("youssef")).doesNotContainKeys("lastReadSeq", "lastDeliveredSeq");
    }

    @Test
    void aReceiptDoesNotReorderTheConversationList() {
        cursors.advance(chat, "youssef", 5, READ);

        var stored = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(chat)))
                .first();
        assertThat(stored.getDate("updatedAt")).isEqualTo(new Date(1_000));
        assertThat(stored.getLong("membersVersion")).isEqualTo(1L);
    }

    private static Document member(String userId, long joinedSeq) {
        return new Document("userId", userId)
                .append("role", "MEMBER")
                .append("joinedAt", new Date())
                .append("joinedSeq", joinedSeq);
    }

    private Document member(String userId) {
        var stored = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(chat)))
                .first();
        return stored.getList("members", Document.class).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow();
    }

    private long cursor(String userId, String field) {
        return ((Number) member(userId).get(field)).longValue();
    }
}
