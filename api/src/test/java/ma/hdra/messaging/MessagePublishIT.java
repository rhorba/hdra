package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.core.ConsumerFactory;
import tools.jackson.databind.json.JsonMapper;

/** Story 2.1: a send publishes one MessageStored to hdra.chat.messages, keyed by conversation, ciphertext only. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MessagePublishIT {

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    ConversationMembers members;

    @Autowired
    MessageBodies bodies;

    @Autowired
    ConsumerFactory<String, String> consumers;

    @Autowired
    JsonMapper json;

    Consumer<String, String> consumer;

    @BeforeEach
    void subscribe() {
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(
                mongo,
                "pub-a",
                "pub-b",
                "pub-c",
                "pub-d",
                "pub-e",
                "pub-f",
                "pub-g",
                "pub-j",
                "pub-k",
                "pub-late",
                "pub-h",
                "pub-i");
        var overrides = new Properties();
        overrides.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        consumer = consumers.createConsumer("publish-it-" + UUID.randomUUID(), "publish-it", null, overrides);
        consumer.subscribe(List.of(MessageStored.TOPIC));
    }

    @AfterEach
    void close() {
        consumer.close();
    }

    @Autowired
    MongoTemplate mongo;

    @Test
    void aSendPublishesOneEventKeyedByConversationWithoutThePlaintext() {
        var conversationId =
                conversations.startDirect("pub-a", "pub-b").conversation().id();

        var ack =
                (Result.Ack) sender.send("pub-a", "phone", conversationId, "m-1", new Content.Text("the plain words"));

        var records = recordsFor(conversationId, Duration.ofSeconds(10), 1);
        assertThat(records).singleElement().satisfies(record -> {
            assertThat(record.key()).isEqualTo(conversationId);
            assertThat(record.value()).doesNotContain("the plain words");
            var event = json.readValue(record.value(), MessageStored.class);
            assertThat(event.seq()).isEqualTo(ack.seq());
            assertThat(event.senderId()).isEqualTo("pub-a");
            assertThat(event.senderDeviceId()).isEqualTo("phone");
            assertThat(event.clientMsgId()).isEqualTo("m-1");
            assertThat(event.createdAt()).isEqualTo(ack.serverTs());
            assertThat(bodies.open(conversationId, event.bodyEnc(), event.keyVersion()))
                    .contains("the plain words");
        });
    }

    @Test
    void aRetryOfTheSameClientMsgIdIsNotPublishedAgain() {
        var conversationId =
                conversations.startDirect("pub-c", "pub-d").conversation().id();

        sender.send("pub-c", "phone", conversationId, "m-1", new Content.Text("once"));
        sender.send("pub-c", "phone", conversationId, "m-1", new Content.Text("once"));

        // Wait past the first record, then make sure no second one follows.
        assertThat(recordsFor(conversationId, Duration.ofSeconds(5), Integer.MAX_VALUE))
                .hasSize(1);
    }

    @Test
    void recipientsAreTheMembersAndAnUnknownConversationHasNone() {
        var group = conversations.createGroup("pub-e", "Family", List.of("pub-f", "pub-g"));

        assertThat(members.recipientsOf(group.id(), 1)).containsExactlyInAnyOrder("pub-e", "pub-f", "pub-g");
        assertThat(members.recipientsOf("not-an-id", 1)).isEmpty();
        assertThat(members.recipientsOf(new org.bson.types.ObjectId().toHexString(), 1))
                .isEmpty();
    }

    @Test
    void aMemberAddedAfterAMessageIsNotARecipientOfIt() {
        var group = conversations.createGroup("pub-j", "Family", List.of("pub-k"));
        sender.send("pub-j", "phone", group.id(), "m-1", new Content.Text("one"));
        sender.send("pub-j", "phone", group.id(), "m-2", new Content.Text("two"));
        conversations.changeMembers("pub-j", group.id(), List.of("pub-late"), List.of()); // joinedSeq 2

        assertThat(members.recipientsOf(group.id(), 2)).containsExactlyInAnyOrder("pub-j", "pub-k");
        assertThat(members.recipientsOf(group.id(), 3)).containsExactlyInAnyOrder("pub-j", "pub-k", "pub-late");
    }

    @Test
    void aBodyThatDoesNotOpenIsEmptyNotAnError() {
        var conversationId =
                conversations.startDirect("pub-h", "pub-i").conversation().id();

        assertThat(bodies.open(conversationId, "garbage".getBytes(StandardCharsets.UTF_8), 1))
                .isEmpty();
        assertThat(bodies.open(conversationId, new byte[64], 99)).isEmpty();
    }

    /** Polls until {@code expected} records for this conversation arrived, or until {@code within} passed. */
    private List<ConsumerRecord<String, String>> recordsFor(String conversationId, Duration within, int expected) {
        var found = new ArrayList<ConsumerRecord<String, String>>();
        long deadline = System.nanoTime() + within.toNanos();
        while (found.size() < expected && System.nanoTime() < deadline) {
            for (var record : consumer.poll(Duration.ofMillis(200))) {
                if (conversationId.equals(record.key())) {
                    found.add(record);
                }
            }
        }
        return found;
    }
}
