package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Reason;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.BodyCipher;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Story 1.4: membership inside the seq update, encrypted storage, input rules (security doc §1, database §3). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MessageSenderIT {

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    BodyCipher cipher;

    /** Story 3.0: only users who have signed in can be put in a conversation. */
    @BeforeEach
    void knownUsers() {
        KnownUsers.register(
                mongo, "uc-a", "uc-b", "ms-a", "ms-b", "nm-a", "nm-b", "iv-a", "iv-b", "sq-a", "sq-b", "sq-c");
    }

    @Test
    void anUpperCaseIdIsTheSameConversationAndItsBodyStillOpensFromTheStoredId() {
        var conversationId =
                conversations.startDirect("uc-a", "uc-b").conversation().id();

        var ack = sender.send("uc-a", "d", conversationId.toUpperCase(), "m-1", new Content.Text("readable later"));

        assertThat(ack).isInstanceOf(Result.Ack.class);
        var doc = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)))
                .first();
        var storedId = doc.getObjectId("conversationId").toHexString();
        var bodyEnc = doc.get("bodyEnc", Binary.class).getData();
        assertThat(cipher.open(storedId, bodyEnc, doc.getInteger("keyVersion"))).isEqualTo("readable later");
        // A retry spelled in lower case is the same message.
        assertThat(sender.send("uc-a", "d", conversationId, "m-1", new Content.Text("readable later")))
                .isEqualTo(ack);
    }

    @Test
    void storesTheMessageEncryptedWithTheSenderFromTheSession() {
        var conversationId =
                conversations.startDirect("ms-a", "ms-b").conversation().id();
        var before = Instant.now();
        var createdAt = conversation(conversationId).getDate("updatedAt").toInstant();

        var ack =
                (Result.Ack) sender.send("ms-a", "laptop", conversationId, "m-1", new Content.Text("plain words here"));

        assertThat(ack.seq()).isPositive();
        assertThat(ack.serverTs())
                .isBetween(before.minusMillis(1), Instant.now().plus(Duration.ofSeconds(1)));
        var doc = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)))
                .first();
        assertThat(doc).isNotNull();
        assertThat(doc.getString("senderId")).isEqualTo("ms-a");
        assertThat(doc.getString("senderDeviceId")).isEqualTo("laptop");
        assertThat(doc.getString("type")).isEqualTo("TEXT");
        assertThat(doc.getInteger("keyVersion")).isEqualTo(1);
        assertThat(doc.containsKey("body")).isFalse();
        // The seq update also bumps updatedAt, which orders the conversation list.
        assertThat(conversation(conversationId).getDate("updatedAt").toInstant())
                .isAfterOrEqualTo(createdAt);
        var bodyEnc = doc.get("bodyEnc", Binary.class).getData();
        assertThat(new String(bodyEnc, StandardCharsets.ISO_8859_1)).doesNotContain("plain words");
    }

    @Test
    void refusesANonMemberWithoutTouchingTheConversation() {
        var conversationId =
                conversations.startDirect("nm-a", "nm-b").conversation().id();

        assertThat(sender.send("nm-intruder", "d", conversationId, "m-1", new Content.Text("let me in")))
                .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
        assertThat(lastSeq(conversationId)).isZero();
        assertThat(mongo.getCollection("messages")
                        .countDocuments(new Document("conversationId", new ObjectId(conversationId))))
                .isZero();
    }

    @Test
    void anUnknownOrMalformedConversationLooksTheSameAsNotBeingAMember() {
        assertThat(sender.send("nm-a", "d", new ObjectId().toHexString(), "m-1", new Content.Text("hi")))
                .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
        assertThat(sender.send("nm-a", "d", "not-an-id", "m-1", new Content.Text("hi")))
                .isEqualTo(new Result.Rejected(Reason.NOT_MEMBER));
    }

    @Test
    void refusesBlankOrOversizedBodies() {
        var conversationId =
                conversations.startDirect("iv-a", "iv-b").conversation().id();

        assertThat(sender.send("iv-a", "d", conversationId, "m-1", new Content.Text(" ")))
                .isEqualTo(new Result.Rejected(Reason.INVALID));
        assertThat(sender.send(
                        "iv-a",
                        "d",
                        conversationId,
                        "m-2",
                        new Content.Text("x".repeat(MessageSender.MAX_BODY_CHARS + 1))))
                .isEqualTo(new Result.Rejected(Reason.INVALID));
        assertThat(lastSeq(conversationId)).isZero();
    }

    @Test
    void seqsRiseWithinAConversationAndStartOverInAnother() {
        var first = conversations.startDirect("sq-a", "sq-b").conversation().id();
        var second = conversations.startDirect("sq-a", "sq-c").conversation().id();

        assertThat(((Result.Ack) sender.send("sq-a", "d", first, "m-1", new Content.Text("1"))).seq())
                .isEqualTo(1);
        assertThat(((Result.Ack) sender.send("sq-b", "d", first, "m-1", new Content.Text("2"))).seq())
                .isEqualTo(2);
        assertThat(((Result.Ack) sender.send("sq-a", "d", second, "m-2", new Content.Text("1"))).seq())
                .isEqualTo(1);
        assertThat(lastSeq(first)).isEqualTo(2);
    }

    private Document conversation(String conversationId) {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
    }

    private long lastSeq(String conversationId) {
        var conversation = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
        var lastSeq = conversation.get("lastSeq", Number.class);
        return lastSeq == null ? 0 : lastSeq.longValue();
    }
}
