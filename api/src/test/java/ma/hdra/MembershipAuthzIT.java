package ma.hdra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;
import ma.hdra.media.application.MediaStore;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.FanoutReady;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Release gate 6 (test strategy): every member-only surface, REST route and WebSocket frame alike, refuses an
 * outsider, a removed member, an unknown id and a malformed id the same way, and changes nothing. The same answer
 * for all four is the point: a refusal must not tell an outsider whether a conversation exists (security doc §1).
 *
 * <p>{@link #everyRouteAndFrameTypeIsCoveredOrDeclaredPublic} keeps the gate complete: a new controller route or frame type
 * fails it until it gets a case here or is added to the public list on purpose.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class MembershipAuthzIT {

    /** Routes and frames with a membership case below. */
    static final Set<String> MEMBER_ONLY = Set.of(
            "GET /api/v1/conversations/{id}/messages",
            "DELETE /api/v1/conversations/{id}/messages/{seq}",
            "GET /api/v1/conversations/{id}/presence",
            "PATCH /api/v1/conversations/{id}/members",
            "PATCH /api/v1/conversations/{id}/members/{userId}",
            "PATCH /api/v1/conversations/{id}",
            "POST /api/v1/conversations/{id}/summary",
            "POST /api/v1/sync",
            "POST /api/v1/media/presign",
            "GET /api/v1/media/{conversationId}/{mediaId}",
            "frame send",
            "frame receipt",
            "frame typing");

    /** Open to any signed-in user (or anyone, for the error page): no conversation id to guard. */
    static final Set<String> PUBLIC = Set.of(
            "GET /api/v1/conversations", // the caller's own list
            "POST /api/v1/conversations", // creating one
            "GET /api/v1/users", // story 3.0: directory search, ids and names only
            "GET /api/v1/flags", // story 5.1: the caller's own enabled flags
            "ANY /error",
            "ANY /error HTML",
            "frame auth",
            "frame ping");

    /** Story 5.1: {@code platform-admin} only, no conversation id; FlagsApiIT checks the 403 and 401. */
    static final Set<String> ADMIN_ONLY = Set.of("GET /api/v1/admin/flags", "PUT /api/v1/admin/flags/{name}");

    static final Duration QUIET = Duration.ofMillis(800);
    static final AtomicInteger RUN = new AtomicInteger();

    enum Caller {
        OUTSIDER,
        REMOVED_MEMBER,
        UNKNOWN_ID,
        MALFORMED_ID
    }

    record Attempt(String userId, String conversationId) {}

    @Autowired
    MockMvc mvc;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    ma.hdra.messaging.MessageSender sender;

    @Autowired
    MediaStore mediaStore;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    RequestMappingHandlerMapping routes;

    @Autowired
    KafkaListenerEndpointRegistry kafkaListeners;

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();
    final List<WsClient> sockets = new ArrayList<>();

    // A group of admin + member with one message, and a former member removed after it was sent.
    String admin;
    String member;
    String removed;
    String stranger;
    String conversationId;
    Map<Caller, Attempt> attempts;
    List<WsClient> watchers;

    @AfterEach
    void closeSockets() throws Exception {
        for (var socket : sockets) {
            socket.close();
        }
    }

    // ---- REST ----

    @Test
    void historyIsRefusedAlike() throws Exception {
        givenAGroupWithAMessage();

        refusedAlikeOverRest(a -> get("/api/v1/conversations/" + a.conversationId() + "/messages"));
    }

    @Test
    void deletingAMessageIsRefusedAlikeAndNothingIsDeleted() throws Exception {
        givenAGroupWithAMessage();

        // Story 4.4: message 1 exists, so an outsider's 404 cannot mean "no such seq".
        refusedAlikeOverRest(a -> delete("/api/v1/conversations/" + a.conversationId() + "/messages/1"));
        var message = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)).append("seq", 1L))
                .first();
        assertThat(message).doesNotContainKey("deletedAt").containsKey("bodyEnc");
    }

    @Test
    void presenceIsRefusedAlike() throws Exception {
        givenAGroupWithAMessage();

        refusedAlikeOverRest(a -> get("/api/v1/conversations/" + a.conversationId() + "/presence"));
    }

    @Test
    void changingMembersIsRefusedAlikeAndNobodyGetsBackIn() throws Exception {
        givenAGroupWithAMessage();

        // Each caller tries to add themselves and to throw the admin out.
        refusedAlikeOverRest(a -> patch("/api/v1/conversations/" + a.conversationId() + "/members")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"add\":[\"" + a.userId() + "\"],\"remove\":[\"" + admin + "\"]}"));
    }

    @Test
    void makingAnAdminIsRefusedAlikeAndNoRoleChanges() throws Exception {
        givenAGroupWithAMessage();

        // Story 7.1: a real member as the target, so an outsider's 404 cannot mean "no such member".
        refusedAlikeOverRest(a -> patch("/api/v1/conversations/" + a.conversationId() + "/members/" + member)
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"role\":\"ADMIN\"}"));
    }

    @Test
    void changingTheSummarySettingIsRefusedAlikeAndNothingChanges() throws Exception {
        givenAGroupWithAMessage();

        // Story 5.2: a valid body in every respect but membership; the stored flag stays absent.
        refusedAlikeOverRest(a -> patch("/api/v1/conversations/" + a.conversationId())
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"summaryEnabled\":true}"));
        assertThat(conversation().getBoolean("summaryEnabled")).isNotEqualTo(Boolean.TRUE);
    }

    @Test
    void summarisingIsRefusedAlikeAndNoQuotaIsTaken() throws Exception {
        givenAGroupWithAMessage();
        // Story 5.2: a group that has opted in, so the refusal can only be about membership.
        conversations.setSummaryEnabled(admin, conversationId, true);

        var answers = refusedAlikeOverRest(a -> post("/api/v1/conversations/" + a.conversationId() + "/summary"));
        assertThat(answers.values()).allSatisfy(answer -> assertThat(answer).contains("Conversation not found."));
        assertThat(redis.keys("hdra:ai:quota:az*")).isEmpty();
    }

    @Test
    void presigningAnUploadIsRefusedAlikeAndNoUrlIsIssued() throws Exception {
        givenAGroupWithAMessage();

        // Story 4.1: a valid request in every respect but membership. The 404 body carries no URL or signature.
        var answers = refusedAlikeOverRest(a -> post("/api/v1/media/presign")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"conversationId\":\"" + a.conversationId() + "\",\"mime\":\"image/jpeg\",\"size\":10}"));
        assertThat(answers.values())
                .allSatisfy(
                        answer -> assertThat(answer).doesNotContain("uploadUrl").doesNotContain("X-Amz"));
    }

    @Test
    void viewingMediaIsRefusedAlikeAndNoUrlIsIssued() throws Exception {
        givenAGroupWithAMessage();
        // Story 4.1: a real image in the group, so an outsider's 404 cannot mean "nothing there".
        var mediaId = UUID.randomUUID().toString();
        var key = "media/" + conversationId + "/" + mediaId;
        var put = mediaStore.presignPut(key, "image/png", 3, Duration.ofMinutes(1));
        var stored = HttpClient.newHttpClient()
                .send(
                        HttpRequest.newBuilder(put.url())
                                .header("Content-Type", "image/png")
                                .PUT(HttpRequest.BodyPublishers.ofByteArray(new byte[] {1, 2, 3}))
                                .build(),
                        HttpResponse.BodyHandlers.ofString());
        assertThat(stored.statusCode()).isEqualTo(200);

        var answers = refusedAlikeOverRest(a -> get("/api/v1/media/" + a.conversationId() + "/" + mediaId));
        assertThat(answers.values())
                .allSatisfy(answer -> assertThat(answer)
                        .contains("Conversation not found.")
                        .doesNotContain("\"url\"")
                        .doesNotContain("X-Amz"));
    }

    @Test
    void syncIgnoresACursorTheCallerHasNoRightToAlike() throws Exception {
        givenAGroupWithAMessage();
        // The stranger has a conversation of their own with a message, so their answer is not trivially empty.
        var own = conversations
                .startDirect(stranger, admin + "-friend")
                .conversation()
                .id();
        assertThat(sender.send(stranger, "phone", own, "own-1", new Content.Text("mine")))
                .isInstanceOf(ma.hdra.messaging.MessageSender.Result.Ack.class);
        var before = conversation();

        // Sync answers 200 for the caller's own conversations; a foreign cursor must change nothing in that answer.
        for (var caller : Caller.values()) {
            var attempt = attempts.get(caller);
            var withCursor = sync(attempt.userId(), "{\"cursors\":{\"" + attempt.conversationId() + "\":0}}");
            var without = sync(attempt.userId(), "{\"cursors\":{}}");
            assertThat(withCursor).as("%s", caller).isEqualTo(without).doesNotContain(conversationId);
            var listed = new java.util.ArrayList<String>();
            json.readTree(withCursor)
                    .get("conversations")
                    .forEach(c -> listed.add(c.get("conversationId").asString()));
            assertThat(listed)
                    .as("%s sees only their own", caller)
                    .isEqualTo(attempt.userId().equals(stranger) ? List.of(own) : List.of());
        }
        assertThat(conversation()).isEqualTo(before);
    }

    // ---- WebSocket ----

    @Test
    void sendIsRefusedAlikeAndNothingIsStoredOrPushed() throws Exception {
        givenAGroupWithAMessage();
        var before = conversation();

        var answers = new EnumMap<Caller, String>(Caller.class);
        for (var caller : Caller.values()) {
            var socket = connect(caller);
            socket.send(sendFrame("m-probe", attempts.get(caller).conversationId(), "let me in"));
            answers.put(caller, socket.next());
        }

        assertThat(answers.values())
                .as("every caller gets the same answer")
                .containsOnly("{\"type\":\"error\",\"clientMsgId\":\"m-probe\",\"code\":\"NOT_MEMBER\"}");
        assertNothingChangedAndNothingPushed("msg", before);
    }

    @Test
    void receiptIsDroppedSilentlyAlikeAndNoCursorMoves() throws Exception {
        givenAGroupWithAMessage();
        var before = conversation();

        for (var caller : Caller.values()) {
            var socket = connect(caller);
            socket.send("{\"type\":\"receipt\",\"conversationId\":\""
                    + attempts.get(caller).conversationId() + "\",\"upToSeq\":1,\"kind\":\"READ\"}");
            assertNoReply(socket);
        }

        assertNothingChangedAndNothingPushed("receipt", before);
    }

    @Test
    void typingIsDroppedSilentlyAlikeAndNobodySeesIt() throws Exception {
        givenAGroupWithAMessage();
        var before = conversation();

        for (var caller : Caller.values()) {
            var socket = connect(caller);
            socket.send("{\"type\":\"typing\",\"conversationId\":\""
                    + attempts.get(caller).conversationId() + "\"}");
            assertNoReply(socket);
        }

        assertNothingChangedAndNothingPushed("typing", before);
    }

    // ---- the gate covers every surface ----

    @Test
    void everyRouteAndFrameTypeIsCoveredOrDeclaredPublic() throws Exception {
        var surfaces = new TreeSet<String>();
        routes.getHandlerMethods().keySet().forEach(info -> {
            var methods = info.getMethodsCondition().getMethods();
            var produces = info.getProducesCondition().getProducibleMediaTypes();
            var suffix = produces.contains(MediaType.TEXT_HTML) ? " HTML" : "";
            for (var path : info.getPatternValues()) {
                if (methods.isEmpty()) {
                    surfaces.add("ANY " + path + suffix);
                }
                methods.forEach(m -> surfaces.add(m.name() + " " + path + suffix));
            }
        });
        var frames = Class.forName("ma.hdra.gateway.adapter.ws.ClientFrame").getAnnotation(JsonSubTypes.class);
        for (var type : frames.value()) {
            surfaces.add("frame " + type.name());
        }

        var declared = new TreeSet<String>(MEMBER_ONLY);
        declared.addAll(PUBLIC);
        declared.addAll(ADMIN_ONLY);
        assertThat(surfaces)
                .as("a route or frame type with no membership case here: add one, or list it PUBLIC on purpose")
                .isSubsetOf(declared);
        assertThat(declared).as("listed but no longer exists: drop it").isSubsetOf(surfaces);
    }

    // ---- setup and checks ----

    private void givenAGroupWithAMessage() throws Exception {
        FanoutReady.await(kafkaListeners);
        var run = "az" + RUN.incrementAndGet() + "-";
        admin = run + "amina";
        member = run + "youssef";
        removed = run + "salma";
        stranger = run + "stranger";
        KnownUsers.register(mongo, admin, member, removed, stranger, admin + "-friend");
        conversationId = conversations
                .createGroup(admin, "Family", List.of(member, removed))
                .id();
        // The remaining members are online throughout, so a leak would reach them; they first take message 1.
        watchers = List.of(open(admin, "laptop"), open(member, "laptop"));
        var sender = WsClient.authenticated(port, admin, "phone");
        sender.send(sendFrame("m-1", conversationId, "family only"));
        assertThat(sender.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT))
                .contains("\"seq\":1");
        sender.close();
        for (var watcher : watchers) {
            assertThat(watcher.nextMatching(f -> f.contains("\"type\":\"msg\""), WsClient.WAIT))
                    .contains("\"seq\":1");
        }
        conversations.changeMembers(admin, conversationId, List.of(), List.of(removed));

        attempts = new EnumMap<>(Map.of(
                Caller.OUTSIDER, new Attempt(stranger, conversationId),
                Caller.REMOVED_MEMBER, new Attempt(removed, conversationId),
                Caller.UNKNOWN_ID, new Attempt(stranger, new ObjectId().toHexString()),
                Caller.MALFORMED_ID, new Attempt(stranger, "not-an-id")));
    }

    /** Every caller gets 404 with one and the same body (bar the request path), and the conversation is untouched. */
    private Map<Caller, String> refusedAlikeOverRest(Function<Attempt, MockHttpServletRequestBuilder> request)
            throws Exception {
        var before = conversation();
        var answers = new EnumMap<Caller, String>(Caller.class);
        for (var caller : Caller.values()) {
            var attempt = attempts.get(caller);
            var response = mvc.perform(request.apply(attempt).with(jwt().jwt(j -> j.subject(attempt.userId()))))
                    .andReturn()
                    .getResponse();
            assertThat(response.getStatus()).as("%s", caller).isEqualTo(404);
            assertThat(response.getContentAsString())
                    .as("%s gets a problem body", caller)
                    .isNotBlank();
            answers.put(caller, response.getContentType() + " " + withoutInstance(response.getContentAsString()));
        }
        assertThat(answers.values())
                .as("every caller gets the same body: %s", answers)
                .containsOnly(answers.get(Caller.OUTSIDER));
        assertThat(conversation()).isEqualTo(before);
        return answers;
    }

    private String sync(String userId, String body) throws Exception {
        var response = mvc.perform(post("/api/v1/sync")
                        .with(jwt().jwt(j -> j.subject(userId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse();
        assertThat(response.getStatus()).isEqualTo(200);
        return response.getContentAsString();
    }

    private String withoutInstance(String body) {
        if (body.isBlank()) {
            return body;
        }
        var node = (ObjectNode) json.readTree(body);
        node.remove("instance");
        return node.toString();
    }

    private void assertNothingChangedAndNothingPushed(String frameType, Document before) throws InterruptedException {
        for (var watcher : watchers) {
            watcher.assertNone(f -> f.contains("\"type\":\"" + frameType + "\""), QUIET);
        }
        assertThat(conversation()).as("cursors, members and lastSeq").isEqualTo(before);
        assertThat(before.getLong("lastSeq")).isEqualTo(1L);
        assertThat(cursor(admin, "lastReadSeq")).isNull();
        assertThat(cursor(member, "lastReadSeq")).isNull();
    }

    /** A dropped frame gets nothing back: the next frame on the socket is the pong. */
    private static void assertNoReply(WsClient socket) throws Exception {
        socket.send("{\"type\":\"ping\"}");
        assertThat(socket.next()).isEqualTo("{\"type\":\"pong\"}");
    }

    private WsClient connect(Caller caller) throws Exception {
        return open(attempts.get(caller).userId(), "d-" + caller.ordinal());
    }

    private WsClient open(String userId, String deviceId) throws Exception {
        var socket = WsClient.authenticated(port, userId, deviceId);
        sockets.add(socket);
        return socket;
    }

    private Document conversation() {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
    }

    private Object cursor(String userId, String field) {
        return conversation().getList("members", Document.class).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow()
                .get(field);
    }

    private static String sendFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }
}
