package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.shared.ratelimit.RateLimiter;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.BinaryMessage;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Story 1.3: /ws protocol, auth deadline, token expiry, frame validation (test strategy §WebSocket). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {
            "hdra.gateway.auth-deadline=1s",
            "hdra.rate-limits.send.burst=5",
            "hdra.rate-limits.send.per-minute=1"
        })
@Import({TestcontainersConfiguration.class, GatewayIT.StubJwt.class})
class GatewayIT {

    static final Duration WAIT = Duration.ofSeconds(5);

    /**
     * {@code user:<sub>} lives an hour, {@code short:<sub>} two seconds, {@code down:} fails like an unreachable
     * Keycloak; anything else is a bad token.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                var parts = token.split(":", 2);
                var ttl = switch (parts[0]) {
                    case "user" -> Duration.ofHours(1);
                    case "short" -> Duration.ofSeconds(2);
                    case "down" -> throw new IllegalStateException("issuer unreachable");
                    default -> throw new BadJwtException("bad token");
                };
                var now = Instant.now();
                return Jwt.withTokenValue(token)
                        .header("alg", "none")
                        .subject(parts[1])
                        .issuedAt(now)
                        .expiresAt(now.plus(ttl))
                        .build();
            };
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    SessionRegistry registry;

    @Autowired
    GatewayHandler handler;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RateLimiter rateLimiter;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    final JsonMapper json = JsonMapper.builder().build();

    /** Story 3.0: only users who have signed in can be put in a conversation. */
    @BeforeEach
    void knownUsers() {
        KnownUsers.register(mongo, "send-a", "send-b", "nm-x", "nm-y", "rl-a", "rl-b", "rc-a", "rc-b", "rc-x", "rc-y");
    }

    @Test
    void authenticatesThenAnswersPings() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:alice\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"authenticated\",\"userId\":\"alice\"}");
        assertThat(registry.sessionsOf("alice")).hasSize(1);

        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closesWhenNoAuthArrivesBeforeTheDeadline() throws Exception {
        var client = connect();

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void closesOnAnInvalidToken() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"forged\",\"deviceId\":\"web-1\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void asksTheClientToRetryLaterWhenTokensCannotBeVerified() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"down:x\",\"deviceId\":\"web-1\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4503);
    }

    @Test
    void closesOnAnyFrameBeforeAuth() throws Exception {
        var client = connect();

        client.send("{\"type\":\"ping\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
        assertThat(client.received).isEmpty();
    }

    @Test
    void closesOnAMalformedFrameBeforeAuth() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:alice\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void answersABadFrameAfterAuthWithAnErrorAndKeepsTheSocket() throws Exception {
        var client = authenticated("bob", "web-1");

        client.send("{\"type\":\"teleport\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"UNKNOWN_TYPE\"}");

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:bob\",\"deviceId\":\"bad id!\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");

        client.send("not json");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"MALFORMED\"}");

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:bob\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"ALREADY_AUTHENTICATED\"}");

        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closesWithTooBigOnAFrameOverSixteenKilobytes() throws Exception {
        var client = authenticated("carol", "web-1");

        client.send("{\"type\":\"ping\",\"pad\":\"" + "x".repeat(FrameCodec.MAX_FRAME_BYTES) + "\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(CloseStatus.TOO_BIG_TO_PROCESS.getCode());
    }

    @Test
    void acceptsATextFrameOfSixteenKilobytes() throws Exception {
        var client = authenticated("carol", "web-2");
        var frame = "{\"type\":\"ping\",\"pad\":\"\"}";

        client.send(frame.replace("\"\"}", "\"" + "x".repeat(FrameCodec.MAX_FRAME_BYTES - frame.length()) + "\"}"));

        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    /** Story 6.4: Tomcat reserves the whole binary buffer per socket, so a frame type we never use gets a small one. */
    @Test
    void closesOnBinaryFramesAndKeepsNoLargeBufferForThem() throws Exception {
        var small = authenticated("carol", "web-3");
        small.session.sendMessage(new BinaryMessage(new byte[16]));
        assertThat(small.closeStatus().getCode()).isEqualTo(CloseStatus.NOT_ACCEPTABLE.getCode());

        var large = authenticated("carol", "web-4");
        large.session.sendMessage(new BinaryMessage(new byte[2 * 1024]));
        assertThat(large.closeStatus().getCode()).isEqualTo(CloseStatus.TOO_BIG_TO_PROCESS.getCode());
    }

    @Test
    void closesWhenTheTokenExpires() throws Exception {
        var client = connect();
        client.send("{\"type\":\"auth\",\"accessToken\":\"short:dave\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).contains("authenticated");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
        awaitTrue(() -> registry.sessionsOf("dave").isEmpty());
    }

    @Test
    void aReconnectFromTheSameDeviceClosesTheOldSocket() throws Exception {
        var first = authenticated("erin", "phone");
        var staleId = registry.sessionsOf("erin").iterator().next().getId();

        var second = authenticated("erin", "phone");
        assertThat(first.closeStatus().getCode()).isEqualTo(4409);

        // Only once the server has processed the old socket's close is "it did not evict the new one" proven.
        awaitTrue(() -> !handler.tracks(staleId));
        assertThat(registry.sessionsOf("erin"))
                .singleElement()
                .satisfies(s -> assertThat(s.getId()).isNotEqualTo(staleId));
        second.send("{\"type\":\"ping\"}");
        assertThat(second.next()).isEqualTo("{\"type\":\"pong\"}");
        second.close();
    }

    // ---- story 4.3: device cap ----

    @Test
    void aSixthDeviceIsClosedWith4429AndAKnownDeviceStillReconnects() throws Exception {
        var devices = new java.util.ArrayList<TestClient>();
        for (int i = 1; i <= 5; i++) {
            devices.add(authenticated("cap-amal", "d" + i));
        }

        var sixth = connect();
        sixth.send("{\"type\":\"auth\",\"accessToken\":\"user:cap-amal\",\"deviceId\":\"d6\"}");

        var status = sixth.closeStatus();
        assertThat(status.getCode()).isEqualTo(4429);
        assertThat(status.getReason()).isEqualTo("too many connections");
        assertThat(sixth.received).isEmpty();
        assertThat(registry.session("cap-amal", "d6")).isEmpty();
        assertThat(redis.opsForHash().hasKey(RouteTable.key("cap-amal"), "d6")).isFalse();

        // A device already routed is never refused at the cap: d3 reconnects, its old socket is replaced (4409).
        var again = authenticated("cap-amal", "d3");
        assertThat(devices.get(2).closeStatus().getCode()).isEqualTo(4409);
        again.send("{\"type\":\"ping\"}");
        assertThat(again.next()).isEqualTo("{\"type\":\"pong\"}");

        // Closing a device frees its slot for a new one.
        devices.getFirst().close();
        awaitTrue(() -> !redis.opsForHash().hasKey(RouteTable.key("cap-amal"), "d1"));
        var newcomer = authenticated("cap-amal", "d6");
        newcomer.close();
        again.close();
        for (var device : devices.subList(1, 5)) {
            device.close();
        }
    }

    @Test
    void acceptsFramesAboveTheContainerDefaultUpToSixteenKilobytes() throws Exception {
        var client = authenticated("gina", "web-1");

        // Tomcat's default buffer is 8 KB; this frame only arrives if the 16 KB limit was applied.
        client.send("{\"type\":\"ping\",\"pad\":\"" + "x".repeat(12 * 1024) + "\"}");

        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closingTheSocketLeavesTheRegistry() throws Exception {
        var phone = authenticated("frank", "phone");
        var laptop = authenticated("frank", "laptop");
        assertThat(registry.sessionsOf("frank")).hasSize(2);

        phone.close();
        awaitTrue(() -> registry.sessionsOf("frank").size() == 1);
        laptop.close();
        awaitTrue(() -> registry.sessionsOf("frank").isEmpty());
    }

    @Test
    void refusesTheHandshakeFromAForeignOrigin() {
        var headers = new WebSocketHttpHeaders();
        headers.setOrigin("https://evil.example");

        assertThatThrownBy(() -> new StandardWebSocketClient()
                        .execute(new TestClient(), headers, uri())
                        .get(WAIT.toSeconds(), TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
    }

    // ---- story 1.4: send ----

    @Test
    void aSendIsAckedWithItsSeqAndARetryGetsTheSameAck() throws Exception {
        var conversationId =
                conversations.startDirect("send-a", "send-b").conversation().id();
        var client = authenticated("send-a", "web-1");

        client.send(sendFrame("m-1", conversationId, "hello"));
        var ack = json.readTree(client.next());
        assertThat(ack.get("type").asString()).isEqualTo("ack");
        assertThat(ack.get("clientMsgId").asString()).isEqualTo("m-1");
        assertThat(ack.get("seq").asLong()).isEqualTo(1);
        assertThat(ack.get("serverTs").asLong()).isPositive();

        client.send(sendFrame("m-1", conversationId, "hello"));
        assertThat(json.readTree(client.next())).isEqualTo(ack);
        client.close();
    }

    @Test
    void aNonMemberGetsAnErrorTiedToItsMessage() throws Exception {
        var conversationId =
                conversations.startDirect("nm-x", "nm-y").conversation().id();
        var client = authenticated("nm-intruder", "web-1");

        client.send(sendFrame("m-9", conversationId, "let me in"));

        assertThat(error(client.next())).containsExactly("m-9", "NOT_MEMBER");

        // A malformed id answers exactly like a real conversation the sender is not in.
        client.send(sendFrame("m-10", "nope", "hi"));
        assertThat(error(client.next())).containsExactly("m-10", "NOT_MEMBER");
        client.close();
    }

    @Test
    void anInvalidSendIsAnsweredAndTheSocketStays() throws Exception {
        var client = authenticated("inv-a", "web-1");

        client.send("{\"type\":\"send\",\"clientMsgId\":\"m-1\",\"conversationId\":\"nope\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");

        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void aBurstAboveTheBucketIsRateLimitedAndAReconnectDoesNotResetIt() throws Exception {
        var conversationId =
                conversations.startDirect("rl-a", "rl-b").conversation().id();
        // The limiter connects to Redis in the background at startup: wait until a check lands there.
        long deadline = System.nanoTime() + Duration.ofSeconds(15).toNanos();
        while (!redis.hasKey("hdra:rl:send:rl-warm")) {
            assertThat(System.nanoTime() - deadline).as("limiter reaches Redis").isNegative();
            rateLimiter.tryAcquire("send", "rl-warm");
            Thread.sleep(100);
        }
        var client = authenticated("rl-a", "web-1");

        for (int i = 0; i < 10; i++) {
            client.send(sendFrame("m-" + i, conversationId, "spam " + i));
        }
        int acks = 0;
        int limited = 0;
        for (int i = 0; i < 10; i++) {
            var frame = json.readTree(client.next());
            if (frame.get("type").asString().equals("ack")) {
                acks++;
            } else if (frame.get("code").asString().equals("RATE_LIMITED")) {
                assertThat(frame.get("clientMsgId").asString()).startsWith("m-");
                limited++;
            }
        }
        // Burst 5, refill one a minute in this test: exactly the burst gets through.
        assertThat(acks).isEqualTo(5);
        assertThat(limited).isEqualTo(5);

        // Story 4.3: the bucket lives in Redis, so closing every socket and reconnecting does not buy a fresh burst.
        client.close();
        awaitTrue(() -> registry.sessionsOf("rl-a").isEmpty());
        assertThat(redis.hasKey("hdra:rl:send:rl-a")).isTrue();
        var again = authenticated("rl-a", "web-1");
        again.send(sendFrame("m-after", conversationId, "still limited"));
        assertThat(error(again.next())).containsExactly("m-after", "RATE_LIMITED");
        again.close();
    }

    // ---- story 2.2: receipt ----

    @Test
    void aReceiptMovesTheCursorWithoutAReply() throws Exception {
        var conversationId =
                conversations.startDirect("rc-a", "rc-b").conversation().id();
        var sender = authenticated("rc-a", "web-1");
        sender.send(sendFrame("m-1", conversationId, "hi"));
        assertThat(json.readTree(sender.next()).get("type").asString()).isEqualTo("ack");
        sender.close();
        var reader = authenticated("rc-b", "web-1");

        reader.send(receiptFrame(conversationId, 1, "READ"));
        // No reply: the next frame is the pong.
        reader.send("{\"type\":\"ping\"}");
        assertThat(reader.next()).isEqualTo("{\"type\":\"pong\"}");

        var readerCursors = member(conversationId, "rc-b");
        assertThat(readerCursors.get("lastReadSeq", Number.class).longValue()).isEqualTo(1L);
        assertThat(readerCursors.get("lastDeliveredSeq", Number.class).longValue())
                .isEqualTo(1L);
        reader.close();
    }

    @Test
    void anInvalidReceiptIsAnsweredAndTheSocketStays() throws Exception {
        var client = authenticated("rc-inv", "web-1");

        client.send(receiptFrame("c", 1, "SEEN"));
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");
        client.send(receiptFrame("c", 0, "READ"));
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");

        // A non-member, an unknown or a malformed id changes nothing and gets no reply, so ids cannot be probed.
        var theirs = conversations.startDirect("rc-x", "rc-y").conversation().id();
        var other = authenticated("rc-x", "web-1");
        other.send(sendFrame("m-1", theirs, "private"));
        assertThat(json.readTree(other.next()).get("type").asString()).isEqualTo("ack");
        other.close();
        client.send(receiptFrame(theirs, 1, "READ"));
        client.send(receiptFrame(new ObjectId().toHexString(), 1, "READ"));
        client.send(receiptFrame("nope", 1, "READ"));
        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        for (var userId : java.util.List.of("rc-x", "rc-y")) {
            assertThat(member(theirs, userId).get("lastReadSeq")).isNull();
        }
        client.close();
    }

    // ---- story 2.3: typing ----

    @Test
    void typingNeverGetsAReplyAndAnInvalidOneIsAnswered() throws Exception {
        var client = authenticated("ty-a", "web-1");

        client.send("{\"type\":\"typing\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");

        // Unknown, malformed or not a member: dropped without a word, so ids cannot be probed.
        client.send("{\"type\":\"typing\",\"conversationId\":\"" + new ObjectId().toHexString() + "\"}");
        client.send("{\"type\":\"typing\",\"conversationId\":\"nope\"}");
        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    private Document member(String conversationId, String userId) {
        var conversation = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
        return conversation.getList("members", Document.class).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow();
    }

    private static String receiptFrame(String conversationId, long upToSeq, String kind) {
        return "{\"type\":\"receipt\",\"conversationId\":\"" + conversationId + "\",\"upToSeq\":" + upToSeq
                + ",\"kind\":\"" + kind + "\"}";
    }

    private static String sendFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }

    private java.util.List<String> error(String frame) {
        JsonNode node = json.readTree(frame);
        assertThat(node.get("type").asString()).isEqualTo("error");
        return java.util.List.of(
                node.get("clientMsgId").asString(), node.get("code").asString());
    }

    private TestClient authenticated(String userId, String deviceId) throws Exception {
        var client = connect();
        client.send("{\"type\":\"auth\",\"accessToken\":\"user:" + userId + "\",\"deviceId\":\"" + deviceId + "\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"authenticated\",\"userId\":\"" + userId + "\"}");
        return client;
    }

    private TestClient connect() throws Exception {
        var client = new TestClient();
        client.session = new StandardWebSocketClient()
                .execute(client, new WebSocketHttpHeaders(), uri())
                .get(WAIT.toSeconds(), TimeUnit.SECONDS);
        return client;
    }

    private URI uri() {
        return URI.create("ws://localhost:" + port + "/ws");
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        var deadline = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("condition not met within %s", WAIT).isBefore(deadline);
            Thread.sleep(50);
        }
    }

    static class TestClient extends TextWebSocketHandler {
        final BlockingQueue<String> received = new LinkedBlockingQueue<>();
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        WebSocketSession session;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            received.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }

        void send(String text) throws Exception {
            session.sendMessage(new TextMessage(text));
        }

        String next() throws InterruptedException {
            var message = received.poll(WAIT.toSeconds(), TimeUnit.SECONDS);
            assertThat(message).as("no frame within %s", WAIT).isNotNull();
            return message;
        }

        CloseStatus closeStatus() throws Exception {
            return closed.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }

        void close() throws Exception {
            session.close();
        }
    }
}
