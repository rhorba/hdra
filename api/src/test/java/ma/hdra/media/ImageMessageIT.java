package ma.hdra.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.media.application.MediaProperties;
import ma.hdra.media.application.MediaStore;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.FanoutReady;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.Document;
import org.bson.types.ObjectId;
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
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.1: IMAGE messages end to end against a real SeaweedFS (ADR-8): presign → upload → send over the socket → ack,
 * live {@code msg} with media, history and sync with media. The store vouches for the object; the client only names it.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class ImageMessageIT {

    static final AtomicInteger RUN = new AtomicInteger();

    @LocalServerPort
    int port;

    @Autowired
    MockMvc mvc;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    MediaStore store;

    @Autowired
    MediaProperties properties;

    @Autowired
    KafkaListenerEndpointRegistry kafkaListeners;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();
    final List<WsClient> sockets = new ArrayList<>();

    String amina;
    String youssef;
    String stranger;
    String family;

    @BeforeEach
    void familyGroup() throws InterruptedException {
        FanoutReady.await(kafkaListeners);
        var run = "img" + RUN.incrementAndGet() + "-";
        amina = run + "amina";
        youssef = run + "youssef";
        stranger = run + "stranger";
        KnownUsers.register(mongo, amina, youssef, stranger);
        family = conversations.createGroup(amina, "Family", List.of(youssef)).id();
    }

    @AfterEach
    void closeSockets() throws Exception {
        for (var socket : sockets) {
            socket.close();
        }
    }

    @Test
    void anUploadedImageIsAckedAndPushedLiveWithItsMediaAndAnEmptyBody() throws Exception {
        var youssefPhone = open(youssef, "phone");
        var aminaLaptop = open(amina, "laptop");
        var aminaPhone = open(amina, "phone");
        var mediaId = uploaded(amina, family, "image/png", 2048);

        aminaPhone.send(imageFrame("i-1", family, mediaId, 640, 480));

        var ack = json.readTree(aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT));
        assertThat(ack.get("clientMsgId").asString()).isEqualTo("i-1");
        assertThat(ack.get("seq").asLong()).isEqualTo(1);
        for (var client : List.of(youssefPhone, aminaLaptop)) {
            var msg = json.readTree(client.nextMatching(f -> f.contains("\"type\":\"msg\""), WsClient.WAIT));
            assertThat(msg.get("messageType").asString()).isEqualTo("IMAGE");
            assertThat(msg.get("body").asString()).isEmpty();
            assertThat(msg.get("senderId").asString()).isEqualTo(amina);
            assertThat(msg.get("media")).isEqualTo(mediaJson(mediaId, "image/png", 2048, 640, 480));
        }

        var stored = message(family, "i-1");
        assertThat(stored.getString("type")).isEqualTo("IMAGE");
        var media = stored.get("media", Document.class);
        // Stored PENDING; the thumbnail job may already have marked these filler bytes FAILED (ThumbnailIT).
        assertThat(media.getString("status")).isIn("PENDING", "FAILED");
        media.remove("status");
        assertThat(media)
                .isEqualTo(new Document("key", "media/" + family + "/" + mediaId)
                        .append("mime", "image/png")
                        .append("size", 2048L)
                        .append("w", 640)
                        .append("h", 480));
    }

    @Test
    void historyAndSyncCarryMediaForImagesAndNoMediaForText() throws Exception {
        var aminaPhone = open(amina, "phone");
        aminaPhone.send(textFrame("t-1", family, "salam"));
        aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT);
        var mediaId = uploaded(amina, family, "image/webp", 99);
        aminaPhone.send(imageFrame("i-2", family, mediaId, 10, 20));
        aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT);

        var history = json.readTree(mvc.perform(get("/api/v1/conversations/" + family + "/messages")
                                .with(jwt().jwt(j -> j.subject(youssef))))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("messages");
        var sync = json.readTree(mvc.perform(post("/api/v1/sync")
                                .with(jwt().jwt(j -> j.subject(youssef)))
                                .contentType(MediaType.APPLICATION_JSON)
                                .content("{\"cursors\":{}}"))
                        .andReturn()
                        .getResponse()
                        .getContentAsString())
                .get("conversations")
                .get(0)
                .get("messages");

        // History is newest first, sync oldest first.
        for (var pair : List.of(List.of(history.get(0), history.get(1)), List.of(sync.get(1), sync.get(0)))) {
            var image = pair.get(0);
            var text = pair.get(1);
            assertThat(image.get("type").asString()).isEqualTo("IMAGE");
            assertThat(image.get("body").asString()).isEmpty();
            assertThat(image.get("media")).isEqualTo(mediaJson(mediaId, "image/webp", 99, 10, 20));
            assertThat(text.get("type").asString()).isEqualTo("TEXT");
            assertThat(text.get("body").asString()).isEqualTo("salam");
            assertThat(text.has("media")).isFalse();
        }
    }

    @Test
    void anImageTheStoreDoesNotVouchForIsInvalidAndNothingIsStored() throws Exception {
        var other = conversations.createGroup(amina, "Work", List.of(youssef)).id();
        var mediaIds = List.of(
                UUID.randomUUID().toString(), // never uploaded
                storedDirectly(family, "image/gif", 10), // a type presign would never have signed
                storedDirectly(family, "image/png", properties.maxBytes() + 1), // over the limit
                uploaded(amina, other, "image/png", 10)); // under another conversation's prefix
        var aminaPhone = open(amina, "phone");

        for (int i = 0; i < mediaIds.size(); i++) {
            aminaPhone.send(imageFrame("bad-" + i, family, mediaIds.get(i), 1, 1));

            assertThat(aminaPhone.next())
                    .isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"bad-" + i + "\",\"code\":\"INVALID\"}");
        }
        assertThat(lastSeq(family)).isZero();
        assertThat(mongo.getCollection("messages").countDocuments(new Document("conversationId", new ObjectId(family))))
                .isZero();
    }

    @Test
    void fieldsThatDoNotFitAnImageAreInvalidForThatMessage() throws Exception {
        var mediaId = uploaded(amina, family, "image/png", 10);
        var aminaPhone = open(amina, "phone");

        aminaPhone.send("{\"type\":\"send\",\"clientMsgId\":\"c-1\",\"conversationId\":\"" + family
                + "\",\"messageType\":\"IMAGE\",\"mediaId\":\"" + mediaId + "\",\"w\":1,\"h\":1,\"body\":\"caption\"}");
        assertThat(aminaPhone.next()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"c-1\",\"code\":\"INVALID\"}");
        aminaPhone.send(imageFrame("c-2", family, mediaId, 0, 1));
        assertThat(aminaPhone.next()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"c-2\",\"code\":\"INVALID\"}");

        assertThat(lastSeq(family)).isZero();
    }

    @Test
    void aNonMemberGetsNotMemberWhetherTheImageExistsOrNot() throws Exception {
        var existing = uploaded(amina, family, "image/png", 10);
        var strangerPhone = open(stranger, "phone");

        for (var mediaId : List.of(existing, UUID.randomUUID().toString())) {
            strangerPhone.send(imageFrame("s-1", family, mediaId, 1, 1));

            assertThat(strangerPhone.next())
                    .isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"s-1\",\"code\":\"NOT_MEMBER\"}");
        }
        assertThat(lastSeq(family)).isZero();
    }

    @Test
    void aRetriedImageGetsTheOriginalAckAndIsStoredOnce() throws Exception {
        var mediaId = uploaded(amina, family, "image/jpeg", 10);
        var aminaPhone = open(amina, "phone");

        aminaPhone.send(imageFrame("r-1", family, mediaId, 1, 1));
        var first = json.readTree(aminaPhone.next());
        aminaPhone.send(imageFrame("r-1", family, mediaId, 1, 1));
        var retry = json.readTree(aminaPhone.next());

        assertThat(first.get("type").asString()).isEqualTo("ack");
        assertThat(retry).isEqualTo(first);
        assertThat(mongo.getCollection("messages")
                        .countDocuments(
                                new Document("conversationId", new ObjectId(family)).append("clientMsgId", "r-1")))
                .isEqualTo(1);
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private WsClient open(String userId, String deviceId) throws Exception {
        var socket = WsClient.authenticated(port, userId, deviceId);
        sockets.add(socket);
        return socket;
    }

    /** Presign over REST, then PUT exactly {@code size} bytes; returns the media id. */
    private String uploaded(String userId, String conversationId, String mime, long size) throws Exception {
        var upload = json.readTree(mvc.perform(post("/api/v1/media/presign")
                        .with(jwt().jwt(j -> j.subject(userId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + conversationId + "\",\"mime\":\"" + mime + "\",\"size\":"
                                + size + "}"))
                .andReturn()
                .getResponse()
                .getContentAsString());
        assertThat(put(upload.get("uploadUrl").asString(), mime, size)).isEqualTo(200);
        return upload.get("mediaId").asString();
    }

    /** An object written straight to the store under the conversation's prefix, bypassing presign's checks. */
    private String storedDirectly(String conversationId, String mime, long size) throws Exception {
        var mediaId = UUID.randomUUID().toString();
        var put = store.presignPut("media/" + conversationId + "/" + mediaId, mime, size, Duration.ofMinutes(1));
        assertThat(put(put.url().toString(), mime, size)).isEqualTo(200);
        return mediaId;
    }

    private int put(String url, String mime, long size) throws Exception {
        var bytes = new byte[Math.toIntExact(size)];
        Arrays.fill(bytes, (byte) 7);
        return http.send(
                        HttpRequest.newBuilder(java.net.URI.create(url))
                                .header("Content-Type", mime)
                                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .statusCode();
    }

    private Document message(String conversationId, String clientMsgId) {
        return mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)).append("clientMsgId", clientMsgId))
                .first();
    }

    private long lastSeq(String conversationId) {
        var conversation = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
        var lastSeq = conversation.get("lastSeq", Number.class);
        return lastSeq == null ? 0 : lastSeq.longValue();
    }

    private JsonNode mediaJson(String mediaId, String mime, long size, int w, int h) {
        return json.readTree("{\"id\":\"" + mediaId + "\",\"mime\":\"" + mime + "\",\"size\":" + size + ",\"w\":" + w
                + ",\"h\":" + h + "}");
    }

    private static String imageFrame(String clientMsgId, String conversationId, String mediaId, int w, int h) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"IMAGE\",\"mediaId\":\"" + mediaId + "\",\"w\":" + w + ",\"h\":" + h + "}";
    }

    private static String textFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }
}
