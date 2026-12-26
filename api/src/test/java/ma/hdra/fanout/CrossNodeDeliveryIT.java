package ma.hdra.fanout;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import ma.hdra.HdraApiApplication;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Release gate 3 (test strategy): two nodes in one JVM share Mongo, Redis and Kafka, each with its own node id. A on
 * node 1 sends; B's device on node 2 receives within 1 s, and so does B's second device on node 1. Story 2.2 reuses the
 * two nodes for receipts, story 2.3 for typing and story 7.1 for group changes, which travel the same node channels.
 */
class CrossNodeDeliveryIT {

    static final Duration GATE = Duration.ofSeconds(1);
    static final Duration QUIET = Duration.ofSeconds(1);
    static final String MSG = "\"type\":\"msg\"";
    static final String RECEIPT = "\"type\":\"receipt\"";
    static final String CHANGED = "\"type\":\"conversation\"";
    static final String TYPING = "\"type\":\"typing\"";

    static MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
    static GenericContainer<?> redis =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));

    static ConfigurableApplicationContext node1;
    static ConfigurableApplicationContext node2;

    final JsonMapper json = JsonMapper.builder().build();

    @BeforeAll
    static void startTwoNodes() throws InterruptedException {
        mongo.start();
        redis.start();
        kafka.start();
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        var masterKey = Base64.getEncoder().encodeToString(key);
        // One after the other: the second waits for nothing but its own startup (migrations already applied).
        node1 = start("node-1", masterKey);
        node2 = start("node-2", masterKey);
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(
                node1.getBean(MongoTemplate.class),
                "x-amina",
                "x-youssef",
                "y-amina",
                "y-youssef",
                "z-amina",
                "z-youssef",
                "z-karim",
                "r-amina",
                "r-youssef",
                "s-amina",
                "s-youssef",
                "s-karim",
                "t-amina",
                "t-youssef",
                "t-salma",
                "g-amina",
                "g-youssef",
                "g-salma",
                "g-karim",
                "u-amina",
                "u-youssef",
                "v-amina",
                "v-friend-0",
                "v-friend-1",
                "v-friend-2",
                "v-friend-3",
                "v-friend-4",
                "v-friend-5");
        awaitAllPartitionsAssigned();
    }

    @AfterAll
    static void stopTwoNodes() {
        for (var node : List.of(node2, node1)) {
            if (node != null) {
                node.close();
            }
        }
        kafka.stop();
        redis.stop();
        mongo.stop();
    }

    @Test
    void aMessageSentOnOneNodeReachesTheRecipientsDevicesOnBothNodesWithinOneSecond() throws Exception {
        var conversationId = node1.getBean(ConversationService.class)
                .startDirect("x-amina", "x-youssef")
                .conversation()
                .id();
        var aminaPhone = connect(node1, "x-amina", "phone");
        var aminaLaptop = connect(node2, "x-amina", "laptop");
        var youssefLaptop = connect(node2, "x-youssef", "laptop");
        var youssefPhone = connect(node1, "x-youssef", "phone");
        // Warm-up: the first message also pays for producer metadata and the first fetch; the gate is about steady
        // state.
        aminaPhone.send(sendFrame("warm-up", conversationId, "warm up"));
        youssefLaptop.nextMatching(f -> f.contains(MSG), WsClient.WAIT);
        youssefPhone.nextMatching(f -> f.contains(MSG), WsClient.WAIT);
        aminaLaptop.nextMatching(f -> f.contains(MSG), WsClient.WAIT);

        long sentAt = System.nanoTime();
        aminaPhone.send(sendFrame("m-1", conversationId, "salam from node 1"));

        // One clock for every device: each must have its msg within 1 s of the send, not of the previous device.
        var pushes = new java.util.ArrayList<JsonNode>();
        for (var device : List.of(youssefLaptop, youssefPhone, aminaLaptop)) {
            pushes.add(json.readTree(device.nextMatching(f -> f.contains("m-1"), leftOf(GATE, sentAt))));
        }
        var ack =
                json.readTree(aminaPhone.nextMatching(f -> f.contains("\"ack\"") && f.contains("m-1"), WsClient.WAIT));
        for (var msg : pushes) {
            assertThat(msg.get("type").asString()).isEqualTo("msg");
            assertThat(msg.get("conversationId").asString()).isEqualTo(conversationId);
            assertThat(msg.get("seq").asLong()).isEqualTo(ack.get("seq").asLong());
            assertThat(msg.get("senderId").asString()).isEqualTo("x-amina");
            assertThat(msg.get("body").asString()).isEqualTo("salam from node 1");
            assertThat(msg.get("serverTs").asLong())
                    .isEqualTo(ack.get("serverTs").asLong());
        }
        // The sending device has the ack; it gets no msg for its own message.
        aminaPhone.assertNone(f -> f.contains(MSG), QUIET);
        for (var device : List.of(aminaPhone, aminaLaptop, youssefLaptop, youssefPhone)) {
            device.close();
        }
    }

    /** Story 6.4: conversations are fanned out in parallel, one consumer per partition; within one, seq order holds. */
    @Test
    void parallelFanOutKeepsEachConversationInOrder() throws Exception {
        for (var node : List.of(node1, node2)) {
            var container = node.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("fanout");
            assertThat(container)
                    .isInstanceOfSatisfying(
                            ConcurrentMessageListenerContainer.class,
                            c -> assertThat(c.getConcurrency()).isEqualTo(6));
        }
        var chats = new java.util.ArrayList<String>();
        for (int i = 0; i < 6; i++) {
            chats.add(node1.getBean(ConversationService.class)
                    .startDirect("v-amina", "v-friend-" + i)
                    .conversation()
                    .id());
        }
        // One sender per chat: together they send more than the per-user burst (rate-limits, 20) allows one user.
        var phones = new java.util.ArrayList<WsClient>();
        for (int i = 0; i < chats.size(); i++) {
            phones.add(connect(node1, "v-friend-" + i, "phone"));
        }
        var laptop = connect(node2, "v-amina", "laptop");

        int perChat = 8;
        for (int n = 0; n < perChat; n++) {
            for (int i = 0; i < chats.size(); i++) {
                phones.get(i).send(sendFrame("m-" + n, chats.get(i), "message " + n));
            }
        }
        for (var phone : phones) {
            for (int n = 0; n < perChat; n++) {
                phone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT);
            }
        }

        var seqs = new java.util.HashMap<String, List<Long>>();
        for (int i = 0; i < perChat * chats.size(); i++) {
            var msg = json.readTree(laptop.nextMatching(f -> f.contains(MSG), WsClient.WAIT));
            seqs.computeIfAbsent(msg.get("conversationId").asString(), c -> new java.util.ArrayList<>())
                    .add(msg.get("seq").asLong());
        }
        assertThat(seqs.keySet()).containsExactlyInAnyOrderElementsOf(chats);
        assertThat(seqs.values())
                .allSatisfy(s ->
                        assertThat(s).hasSize(perChat).doesNotHaveDuplicates().isSorted());
        for (var phone : phones) {
            phone.close();
        }
        laptop.close();
    }

    @Test
    void aNonMembersDevicesGetNothing() throws Exception {
        var conversationId = node1.getBean(ConversationService.class)
                .startDirect("y-amina", "y-youssef")
                .conversation()
                .id();
        var aminaPhone = connect(node1, "y-amina", "phone");
        var youssefLaptop = connect(node2, "y-youssef", "laptop");
        var stranger = connect(node2, "y-stranger", "laptop");

        aminaPhone.send(sendFrame("m-1", conversationId, "private"));

        youssefLaptop.nextMatching(f -> f.contains(MSG), WsClient.WAIT);
        stranger.assertNone(f -> f.contains(MSG), QUIET);
        for (var device : List.of(aminaPhone, youssefLaptop, stranger)) {
            device.close();
        }
    }

    @Test
    void aRedeliveredRecordDoesNotReachAMemberAddedAfterIt() throws Exception {
        var conversations = node1.getBean(ConversationService.class);
        var group = conversations.createGroup("z-amina", "Family", List.of("z-youssef"));
        var aminaPhone = connect(node1, "z-amina", "phone");
        var youssefLaptop = connect(node2, "z-youssef", "laptop");
        var karimLaptop = connect(node2, "z-karim", "laptop");
        aminaPhone.send(sendFrame("m-1", group.id(), "before karim"));
        youssefLaptop.nextMatching(f -> f.contains("m-1"), WsClient.WAIT);
        conversations.changeMembers("z-amina", group.id(), List.of("z-karim"), List.of()); // joinedSeq 1

        // The same record again, as a rebalance or a late consumer would deliver it after Karim joined.
        var stored = storedEvent(group.id(), 1);
        node1.getBean(KafkaTemplate.class)
                .send(MessageStored.TOPIC, group.id(), json.writeValueAsString(stored))
                .get();

        youssefLaptop.nextMatching(f -> f.contains("m-1"), WsClient.WAIT); // members before it still get it
        karimLaptop.assertNone(f -> f.contains(MSG), QUIET);
        for (var device : List.of(aminaPhone, youssefLaptop, karimLaptop)) {
            device.close();
        }
    }

    // ---- story 2.2: receipts ----

    @Test
    void aReadReceiptReachesEveryOtherDeviceOfTheMembersOnBothNodesOnceOnly() throws Exception {
        var conversationId = node1.getBean(ConversationService.class)
                .startDirect("r-amina", "r-youssef")
                .conversation()
                .id();
        var aminaPhone = connect(node1, "r-amina", "phone");
        var aminaLaptop = connect(node2, "r-amina", "laptop");
        var youssefLaptop = connect(node2, "r-youssef", "laptop");
        var youssefPhone = connect(node1, "r-youssef", "phone");
        aminaPhone.send(sendFrame("m-1", conversationId, "read me"));
        var seq = json.readTree(youssefLaptop.nextMatching(f -> f.contains("m-1"), WsClient.WAIT))
                .get("seq")
                .asLong();

        youssefLaptop.send(receiptFrame(conversationId, seq, "READ"));

        // The sender's devices show the ticks; the reader's other device clears its unread badge.
        for (var device : List.of(aminaPhone, aminaLaptop, youssefPhone)) {
            var receipt = json.readTree(device.nextMatching(f -> f.contains(RECEIPT), WsClient.WAIT));
            assertThat(receipt.get("conversationId").asString()).isEqualTo(conversationId);
            assertThat(receipt.get("userId").asString()).isEqualTo("r-youssef");
            assertThat(receipt.get("upToSeq").asLong()).isEqualTo(seq);
            assertThat(receipt.get("kind").asString()).isEqualTo("READ");
        }
        // The reporting device knows already, and a repeat moves no cursor, so it is not pushed again.
        youssefLaptop.send(receiptFrame(conversationId, seq, "READ"));
        youssefLaptop.send(receiptFrame(conversationId, seq, "DELIVERED"));
        for (var device : List.of(youssefLaptop, aminaPhone, aminaLaptop, youssefPhone)) {
            device.assertNone(f -> f.contains(RECEIPT), QUIET);
            device.close();
        }
    }

    @Test
    void aReceiptSkipsMembersWhoJoinedAfterItAndNonMembers() throws Exception {
        var conversations = node1.getBean(ConversationService.class);
        var group = conversations.createGroup("s-amina", "Family", List.of("s-youssef"));
        var aminaPhone = connect(node1, "s-amina", "phone");
        var youssefLaptop = connect(node2, "s-youssef", "laptop");
        aminaPhone.send(sendFrame("m-1", group.id(), "before karim"));
        youssefLaptop.nextMatching(f -> f.contains("m-1"), WsClient.WAIT);
        conversations.changeMembers("s-amina", group.id(), List.of("s-karim"), List.of()); // joinedSeq 1
        var karimLaptop = connect(node2, "s-karim", "laptop");
        var stranger = connect(node1, "s-stranger", "laptop");

        youssefLaptop.send(receiptFrame(group.id(), 1, "DELIVERED"));

        aminaPhone.nextMatching(f -> f.contains(RECEIPT), WsClient.WAIT);
        for (var device : List.of(karimLaptop, stranger)) {
            device.assertNone(f -> f.contains(RECEIPT), QUIET);
        }
        for (var device : List.of(aminaPhone, youssefLaptop, karimLaptop, stranger)) {
            device.close();
        }
    }

    // ---- story 2.3: typing ----

    @Test
    void typingReachesTheOtherMembersOnBothNodesButNotTheTypistsOwnDevicesAndIsThrottled() throws Exception {
        var group = node1.getBean(ConversationService.class)
                .createGroup("t-amina", "Family", List.of("t-youssef", "t-salma"));
        var aminaPhone = connect(node1, "t-amina", "phone");
        var aminaLaptop = connect(node2, "t-amina", "laptop");
        var youssefLaptop = connect(node2, "t-youssef", "laptop");
        var salmaPhone = connect(node1, "t-salma", "phone");

        aminaPhone.send(typingFrame(group.id()));

        for (var device : List.of(youssefLaptop, salmaPhone)) {
            var typing = json.readTree(device.nextMatching(f -> f.contains(TYPING), WsClient.WAIT));
            assertThat(typing.get("conversationId").asString()).isEqualTo(group.id());
            assertThat(typing.get("userId").asString()).isEqualTo("t-amina");
        }
        // Within 3 s of the last push: dropped on the node that received it.
        aminaPhone.send(typingFrame(group.id()));
        for (var device : List.of(aminaPhone, aminaLaptop, youssefLaptop, salmaPhone)) {
            device.assertNone(f -> f.contains(TYPING), QUIET);
            device.close();
        }
    }

    @Test
    void aNonMembersTypingReachesNobody() throws Exception {
        var chat = node1.getBean(ConversationService.class)
                .startDirect("u-amina", "u-youssef")
                .conversation()
                .id();
        var youssefLaptop = connect(node2, "u-youssef", "laptop");
        var aminaPhone = connect(node1, "u-amina", "phone");
        var stranger = connect(node1, "u-stranger", "laptop");

        stranger.send(typingFrame(chat));
        aminaPhone.send(typingFrame(chat));

        // Typing works, and the first (only) typing Youssef sees is Amina's.
        var typing = json.readTree(youssefLaptop.nextMatching(f -> f.contains(TYPING), WsClient.WAIT));
        assertThat(typing.get("userId").asString()).isEqualTo("u-amina");
        youssefLaptop.assertNone(f -> f.contains(TYPING), QUIET);
        for (var device : List.of(youssefLaptop, aminaPhone, stranger)) {
            device.close();
        }
    }

    // ---- story 7.1: group changes ----

    @Test
    void aGroupChangeReachesTheMembersBeforeAndAfterItOnBothNodes() throws Exception {
        var conversations = node1.getBean(ConversationService.class);
        var aminaPhone = connect(node1, "g-amina", "phone");
        var aminaLaptop = connect(node2, "g-amina", "laptop");
        var youssefLaptop = connect(node2, "g-youssef", "laptop");
        var salmaPhone = connect(node1, "g-salma", "phone");
        var karimLaptop = connect(node2, "g-karim", "laptop");
        var stranger = connect(node2, "g-stranger", "laptop");

        // Created: every member, the creator's devices included.
        var id = conversations
                .createGroup("g-amina", "Family", List.of("g-youssef", "g-salma"))
                .id();
        var members = List.of(aminaPhone, aminaLaptop, youssefLaptop, salmaPhone);
        assertToldOnce(id, members);

        // Swapped: the one removed and the one added both hear of it.
        conversations.changeMembers("g-amina", id, List.of("g-karim"), List.of("g-salma"));
        assertToldOnce(id, List.of(aminaPhone, aminaLaptop, youssefLaptop, salmaPhone, karimLaptop));

        // A new admin: the members of now, no longer Salma.
        conversations.makeAdmin("g-amina", id, "g-youssef");
        assertToldOnce(id, List.of(aminaPhone, aminaLaptop, youssefLaptop, karimLaptop));

        // Nothing changed, nothing sent.
        conversations.makeAdmin("g-amina", id, "g-youssef");
        conversations.changeMembers("g-amina", id, List.of("g-karim"), List.of());
        for (var device : List.of(aminaPhone, aminaLaptop, youssefLaptop, salmaPhone, karimLaptop, stranger)) {
            device.assertNone(f -> f.contains(CHANGED), QUIET);
            device.close();
        }
    }

    private void assertToldOnce(String conversationId, List<WsClient> devices) throws Exception {
        for (var device : devices) {
            var frame = json.readTree(device.nextMatching(f -> f.contains(CHANGED), WsClient.WAIT));
            assertThat(frame)
                    .isEqualTo(
                            json.readTree("{\"type\":\"conversation\",\"conversationId\":\"" + conversationId + "\"}"));
        }
    }

    /** The MessageStored the send published, rebuilt from the stored document. */
    private static MessageStored storedEvent(String conversationId, long seq) {
        var doc = node1.getBean(MongoTemplate.class)
                .getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)).append("seq", seq))
                .first();
        return new MessageStored(
                conversationId,
                seq,
                doc.getString("senderId"),
                doc.getString("senderDeviceId"),
                doc.getString("clientMsgId"),
                doc.getString("type"),
                doc.get("bodyEnc", Binary.class).getData(),
                doc.getInteger("keyVersion"),
                doc.getDate("createdAt").toInstant());
    }

    private static ConfigurableApplicationContext start(String nodeId, String masterKey) {
        // Command-line arguments: they outrank application.yml, whose ${HDRA_MASTER_KEY:} placeholders would win over
        // default properties. Each argument splits at its first '=' only.
        return new SpringApplicationBuilder(HdraApiApplication.class, StubJwt.class)
                .run(
                        "--server.port=0",
                        "--hdra.node-id=" + nodeId,
                        "--hdra.crypto.master-key=" + masterKey,
                        "--spring.mongodb.uri=" + mongo.getReplicaSetUrl("hdra"),
                        "--spring.data.redis.url=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379),
                        "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers());
    }

    /** The fan-out group starts at the latest offset, so a record sent before assignment would never be pushed. */
    private static void awaitAllPartitionsAssigned() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (assigned(node1) + assigned(node2) < 6) {
            assertThat(System.nanoTime())
                    .as("fan-out partitions not assigned in time")
                    .isLessThan(deadline);
            Thread.sleep(200);
        }
    }

    private static int assigned(ConfigurableApplicationContext node) {
        var container = node.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("fanout");
        var partitions = container == null ? null : container.getAssignedPartitions();
        return partitions == null ? 0 : partitions.size();
    }

    /** What is left of {@code budget} since {@code startNanos}; at least 1 ms, so a late frame fails the poll. */
    private static Duration leftOf(Duration budget, long startNanos) {
        long left = budget.toNanos() - (System.nanoTime() - startNanos);
        return Duration.ofNanos(Math.max(left, 1_000_000));
    }

    /** Authenticated, and its route written: the gateway answers before the route write. */
    private static WsClient connect(ConfigurableApplicationContext node, String userId, String deviceId)
            throws Exception {
        var client = WsClient.authenticated(port(node), userId, deviceId);
        var redis = node.getBean(StringRedisTemplate.class);
        long deadline = System.nanoTime() + WsClient.WAIT.toNanos();
        while (redis.opsForHash().get("route:" + userId, deviceId) == null) {
            assertThat(System.nanoTime()).as("route not written in time").isLessThan(deadline);
            Thread.sleep(20);
        }
        return client;
    }

    private static int port(ConfigurableApplicationContext node) {
        return Integer.parseInt(node.getEnvironment().getRequiredProperty("local.server.port"));
    }

    private static String typingFrame(String conversationId) {
        return "{\"type\":\"typing\",\"conversationId\":\"" + conversationId + "\"}";
    }

    private static String receiptFrame(String conversationId, long upToSeq, String kind) {
        return "{\"type\":\"receipt\",\"conversationId\":\"" + conversationId + "\",\"upToSeq\":" + upToSeq
                + ",\"kind\":\"" + kind + "\"}";
    }

    private static String sendFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }
}
