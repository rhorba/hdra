package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.BodyCipher;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.MessageRepository;
import ma.hdra.support.FanoutReady;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.4, batch 2: the DELETE event reaches every device. Online devices get it live as a {@code msg} frame, the
 * deleter's own included (the delete came over REST, from no device); a device that was offline gets it, and the
 * tombstone, from sync. Same context as {@code ImageMessageIT}, so the two share one Spring context.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class DeleteFanoutIT {

    static final AtomicInteger RUN = new AtomicInteger();
    static final Duration QUIET = Duration.ofSeconds(1);
    static final String DELETE_FRAME = "\"messageType\":\"DELETE\"";

    @LocalServerPort
    int port;

    @Autowired
    MockMvc mvc;

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MessageRepository repository;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    KafkaListenerEndpointRegistry kafkaListeners;

    @Autowired
    KafkaTemplate<String, String> kafka;

    @Autowired
    BodyCipher cipher;

    /** The mapper the Kafka consumers (fan-out, thumbnails) are given, not a default one. */
    @Autowired
    JsonMapper springJson;

    final JsonMapper json = JsonMapper.builder().build();
    final List<WsClient> sockets = new ArrayList<>();

    String amina;
    String youssef;
    String family;

    @BeforeEach
    void familyGroup() throws InterruptedException {
        FanoutReady.await(kafkaListeners);
        var run = "delfan" + RUN.incrementAndGet() + "-";
        amina = run + "amina";
        youssef = run + "youssef";
        KnownUsers.register(mongo, amina, youssef);
        family = conversations.createGroup(amina, "Family", List.of(youssef)).id();
    }

    @AfterEach
    void closeSockets() throws Exception {
        for (var socket : sockets) {
            socket.close();
        }
    }

    @Test
    void everyOnlineDeviceOfEveryMemberGetsTheDeleteEventTheDeletersOwnIncluded() throws Exception {
        var aminaPhone = open(amina, "phone");
        var aminaLaptop = open(amina, "laptop");
        var youssefPhone = open(youssef, "phone");
        send(amina, "phone", "m-1", "oops");
        youssefPhone.nextMatching(f -> f.contains("m-1"), WsClient.WAIT);

        mvc.perform(delete("/api/v1/conversations/{id}/messages/{seq}", family, 1)
                        .with(as(amina)))
                .andExpect(status().isNoContent());

        for (var device : List.of(aminaPhone, aminaLaptop, youssefPhone)) {
            var msg = json.readTree(device.nextMatching(f -> f.contains(DELETE_FRAME), WsClient.WAIT));
            assertThat(msg.get("type").asString()).isEqualTo("msg");
            assertThat(msg.get("conversationId").asString()).isEqualTo(family);
            assertThat(msg.get("seq").asLong()).isEqualTo(2);
            assertThat(msg.get("targetSeq").asLong()).isEqualTo(1);
            assertThat(msg.get("senderId").asString()).isEqualTo(amina);
            assertThat(msg.get("clientMsgId").asString()).isEqualTo("delete:1");
            assertThat(msg.get("body").asString()).isEmpty();
            assertThat(msg.has("media")).isFalse();
        }
        // Once each: a repeated delete writes and publishes nothing.
        mvc.perform(delete("/api/v1/conversations/{id}/messages/{seq}", family, 1)
                        .with(as(amina)))
                .andExpect(status().isNoContent());
        for (var device : List.of(aminaPhone, aminaLaptop, youssefPhone)) {
            device.assertNone(f -> f.contains(DELETE_FRAME), QUIET);
        }
    }

    @Test
    void aDeviceOfflineDuringTheDeleteGetsTheTombstoneAndTheEventFromItsOldCursor() throws Exception {
        send(amina, "phone", "m-1", "oops");
        send(youssef, "phone", "m-2", "what?");
        // Youssef's tablet holds nothing yet (cursor 0); his phone already holds both messages (cursor 2).
        mvc.perform(delete("/api/v1/conversations/{id}/messages/{seq}", family, 1)
                        .with(as(amina)))
                .andExpect(status().isNoContent());

        var tablet = sync(youssef, 0);
        assertThat(seqs(tablet)).containsExactly(1L, 2L, 3L);
        var tombstone = tablet.get(0);
        assertThat(tombstone.get("type").asString()).isEqualTo("TEXT");
        assertThat(tombstone.get("deleted").asBoolean()).isTrue();
        assertThat(tombstone.get("unreadable").asBoolean()).isFalse();
        assertThat(tombstone.get("body").isNull()).isTrue();
        assertThat(tombstone.has("media")).isFalse();
        assertThat(tablet.get(1).get("body").asString()).isEqualTo("what?");
        var event = tablet.get(2);
        assertThat(event.get("type").asString()).isEqualTo("DELETE");
        assertThat(event.get("targetSeq").asLong()).isEqualTo(1);
        assertThat(event.get("unreadable").asBoolean()).isFalse();
        assertThat(event.get("deleted").asBoolean()).isFalse();
        assertThat(event.get("body").isNull()).isTrue();

        // The phone already showed message 1: the event alone tells it which one to replace.
        var phone = sync(youssef, 2);
        assertThat(seqs(phone)).containsExactly(3L);
        assertThat(phone.getFirst().get("targetSeq").asLong()).isEqualTo(1);
    }

    @Test
    void aDeleteWhoseEventWasNeverPublishedIsStillReachableThroughSync() throws Exception {
        send(amina, "phone", "m-1", "oops");

        // The repository alone: committed, never published, as when the Kafka publish fails after the commit.
        assertThat(repository
                        .deleteForEveryone(
                                family,
                                1,
                                amina,
                                java.time.Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS))
                        .outcome())
                .isEqualTo(MessageRepository.DeleteOutcome.DELETED);

        var messages = sync(youssef, 1);
        assertThat(seqs(messages)).containsExactly(2L);
        assertThat(messages.getFirst().get("type").asString()).isEqualTo("DELETE");
        assertThat(messages.getFirst().get("targetSeq").asLong()).isEqualTo(1);
    }

    // --- rolling deploy: events written by the other version ------------------------------------------------------

    /** An event a pre-4.4 node put on the topic (no targetSeq field) is still read and pushed by this one. */
    @Test
    void aPre44EventOnTheTopicIsStillPushedAsATextMessage() throws Exception {
        var youssefPhone = open(youssef, "phone");
        var sealed = cipher.seal(family, "from an old node");
        var old = "{\"conversationId\":\"" + family + "\",\"seq\":1,\"senderId\":\"" + amina
                + "\",\"senderDeviceId\":\"phone\",\"clientMsgId\":\"old-1\",\"messageType\":\"TEXT\","
                + "\"bodyEnc\":\"" + java.util.Base64.getEncoder().encodeToString(sealed.bodyEnc())
                + "\",\"keyVersion\":" + sealed.keyVersion()
                + ",\"createdAt\":\"2026-12-15T10:00:00Z\",\"media\":null}";
        assertThat(old).doesNotContain("targetSeq");

        kafka.send(MessageStored.TOPIC, family, old).get();

        var msg = json.readTree(youssefPhone.nextMatching(f -> f.contains("old-1"), WsClient.WAIT));
        assertThat(msg.get("type").asString()).isEqualTo("msg");
        assertThat(msg.get("messageType").asString()).isEqualTo("TEXT");
        assertThat(msg.get("body").asString()).isEqualTo("from an old node");
        assertThat(msg.has("targetSeq")).isFalse();
    }

    /**
     * What a pre-4.4 node meets when it reads a 4.4 event: a field its MessageStored does not have. Simulated here by
     * an extra unknown field on this version's record, read with the consumers' own mapper.
     */
    @Test
    void theConsumersMapperToleratesAFieldItDoesNotKnow() {
        var newer = "{\"conversationId\":\"c-1\",\"seq\":8,\"senderId\":\"amina\",\"senderDeviceId\":null,"
                + "\"clientMsgId\":\"delete:3\",\"messageType\":\"DELETE\",\"bodyEnc\":null,\"keyVersion\":0,"
                + "\"createdAt\":\"1970-01-01T00:00:00Z\",\"media\":null,\"targetSeq\":3,\"fieldFromTheFuture\":true}";

        var read = springJson.readValue(newer, MessageStored.class);

        assertThat(read.targetSeq()).isEqualTo(3L);
        assertThat(read.messageType()).isEqualTo("DELETE");
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private WsClient open(String userId, String deviceId) throws Exception {
        var client = WsClient.authenticated(port, userId, deviceId);
        sockets.add(client);
        return client;
    }

    private void send(String senderId, String deviceId, String clientMsgId, String body) {
        assertThat(sender.send(senderId, deviceId, family, clientMsgId, new Content.Text(body)))
                .isInstanceOf(Result.Ack.class);
    }

    private List<JsonNode> sync(String userId, long cursor) throws Exception {
        var body = mvc.perform(post("/api/v1/sync")
                        .with(as(userId))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"cursors\":{\"" + family + "\":" + cursor + "}}"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();
        var conversations = json.readTree(body).get("conversations");
        assertThat(conversations).hasSize(1);
        var messages = new ArrayList<JsonNode>();
        conversations.get(0).get("messages").forEach(messages::add);
        return messages;
    }

    private static List<Long> seqs(List<JsonNode> messages) {
        return messages.stream().map(m -> m.get("seq").asLong()).toList();
    }
}
