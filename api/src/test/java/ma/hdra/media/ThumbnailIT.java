package ma.hdra.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.media.application.MediaKeys;
import ma.hdra.media.application.MediaStore;
import ma.hdra.media.application.ThumbnailService;
import ma.hdra.messaging.MediaProcessing;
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
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.1: the thumbnail consumer group end to end against real SeaweedFS, Kafka and Mongo: presign → PUT → send →
 * {@code hdra-media} consumes → a JPEG at {@code {key}-thumb} and media READY with the measured size, or FAILED for
 * bytes that are not an image. Shares ImageMessageIT's context (same configuration).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class ThumbnailIT {

    static final AtomicInteger RUN = new AtomicInteger();
    static final Duration SETTLE = Duration.ofSeconds(30);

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
    MediaProcessing processing;

    @Autowired
    ThumbnailService thumbnails;

    @Autowired
    KafkaListenerEndpointRegistry kafkaListeners;

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();
    final List<WsClient> sockets = new ArrayList<>();

    String amina;
    String youssef;
    String family;
    WsClient aminaPhone;

    @BeforeEach
    void familyGroup() throws Exception {
        FanoutReady.await(kafkaListeners, "media-thumbnails");
        var run = "thumb" + RUN.incrementAndGet() + "-";
        amina = run + "amina";
        youssef = run + "youssef";
        KnownUsers.register(mongo, amina, youssef);
        family = conversations.createGroup(amina, "Family", List.of(youssef)).id();
        aminaPhone = WsClient.authenticated(port, amina, "phone");
        sockets.add(aminaPhone);
    }

    @AfterEach
    void closeSockets() throws Exception {
        for (var socket : sockets) {
            socket.close();
        }
    }

    @Test
    void eachAllowedFormatGetsAJpegThumbnailAndBecomesReadyWithItsRealSize() throws Exception {
        record Upload(String mime, byte[] bytes, int w, int h) {}
        var uploads = List.of(
                new Upload("image/jpeg", encode(opaque(2000, 1000), "jpg"), 2000, 1000),
                new Upload("image/png", encode(opaque(300, 900), "png"), 300, 900),
                new Upload("image/webp", fixture("/media/transparent.webp"), 800, 400));

        for (int i = 0; i < uploads.size(); i++) {
            var upload = uploads.get(i);
            var mediaId = uploaded(upload.mime(), upload.bytes());
            var key = MediaKeys.keyOf(family, UUID.fromString(mediaId));

            // The client claims 1 x 1; the job replaces that with the size in the image's header.
            aminaPhone.send(imageFrame("ok-" + i, mediaId, 1, 1));
            aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT);

            var media = settled("ok-" + i);
            assertThat(media.getString("status")).as(upload.mime()).isEqualTo("READY");
            assertThat(media.getInteger("w")).isEqualTo(upload.w());
            assertThat(media.getInteger("h")).isEqualTo(upload.h());
            assertThat(media.getString("thumbKey")).isEqualTo(key + "-thumb");

            assertThat(store.head(key + "-thumb"))
                    .hasValueSatisfying(o -> assertThat(o.contentType()).isEqualTo("image/jpeg"));
            var thumb = ImageIO.read(new ByteArrayInputStream(
                    store.get(key + "-thumb", 1_000_000).orElseThrow()));
            assertThat(Math.max(thumb.getWidth(), thumb.getHeight())).isEqualTo(320);

            var view = json.readTree(mvc.perform(get("/api/v1/media/" + family + "/" + mediaId)
                            .param("variant", "thumb")
                            .with(jwt().jwt(j -> j.subject(youssef))))
                    .andReturn()
                    .getResponse()
                    .getContentAsString());
            assertThat(URI.create(view.get("url").asString()).getPath()).endsWith(mediaId + "-thumb");
        }
    }

    @Test
    void garbageUploadedAsPngBecomesFailedAndNoThumbnailIsWritten() throws Exception {
        var garbage = new byte[4096];
        Arrays.fill(garbage, (byte) 7);
        var mediaId = uploaded("image/png", garbage);

        aminaPhone.send(imageFrame("bad-1", mediaId, 640, 480));
        aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT);

        var media = settled("bad-1");
        assertThat(media.getString("status")).isEqualTo("FAILED");
        assertThat(media.containsKey("thumbKey")).isFalse();
        assertThat(media.getInteger("w")).isEqualTo(640); // the claim stays: nothing was measured
        var key = MediaKeys.keyOf(family, UUID.fromString(mediaId));
        assertThat(store.head(MediaKeys.thumbKeyOf(key))).isEmpty();
    }

    @Test
    void aReplayedEventOrLateReportAfterSettlingChangesNothing() throws Exception {
        var mediaId = uploaded("image/png", encode(opaque(100, 50), "png"));
        aminaPhone.send(imageFrame("re-1", mediaId, 1, 1));
        var seq = json.readTree(aminaPhone.nextMatching(f -> f.contains("\"ack\""), WsClient.WAIT))
                .get("seq")
                .asLong();
        var ready = settled("re-1");

        thumbnails.thumbnail(family, seq, mediaId); // the same event consumed again
        processing.thumbnailFailed(family, seq);
        processing.thumbnailReady(family, seq, 9, 9, "other-thumb");

        assertThat(media("re-1")).isEqualTo(ready);
        assertThat(ready.getString("status")).isEqualTo("READY");
    }

    @Test
    void theStoreReadsBoundedAndReportsAMissingObjectAsEmpty() throws Exception {
        var mediaId = uploaded("image/png", encode(opaque(64, 64), "png"));
        var key = MediaKeys.keyOf(family, UUID.fromString(mediaId));

        assertThat(store.get("media/" + family + "/" + UUID.randomUUID(), 100)).isEmpty();
        assertThatThrownBy(() -> store.get(key, 10)).isInstanceOf(MediaStore.TooLargeException.class);
        assertThat(store.get(key, 5_242_880)).isPresent();
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    /** Presign over REST, then PUT exactly these bytes; returns the media id. */
    private String uploaded(String mime, byte[] bytes) throws Exception {
        var upload = json.readTree(mvc.perform(post("/api/v1/media/presign")
                        .with(jwt().jwt(j -> j.subject(amina)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"conversationId\":\"" + family + "\",\"mime\":\"" + mime + "\",\"size\":"
                                + bytes.length + "}"))
                .andReturn()
                .getResponse()
                .getContentAsString());
        var status = http.send(
                        HttpRequest.newBuilder(
                                        URI.create(upload.get("uploadUrl").asString()))
                                .header("Content-Type", mime)
                                .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
                                .build(),
                        HttpResponse.BodyHandlers.ofString())
                .statusCode();
        assertThat(status).isEqualTo(200);
        return upload.get("mediaId").asString();
    }

    /** The message's media once the job has moved it off PENDING. */
    private Document settled(String clientMsgId) throws InterruptedException {
        long deadline = System.nanoTime() + SETTLE.toNanos();
        while (true) {
            var media = media(clientMsgId);
            if (media != null && !"PENDING".equals(media.getString("status"))) {
                return media;
            }
            assertThat(System.nanoTime()).as("media still PENDING").isLessThan(deadline);
            Thread.sleep(100);
        }
    }

    private Document media(String clientMsgId) {
        var message = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(family)).append("clientMsgId", clientMsgId))
                .first();
        return message == null ? null : message.get("media", Document.class);
    }

    private static BufferedImage opaque(int w, int h) {
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var g = image.createGraphics();
        g.setColor(Color.CYAN);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return image;
    }

    private static byte[] encode(BufferedImage image, String format) throws Exception {
        var out = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, out)).isTrue();
        return out.toByteArray();
    }

    private static byte[] fixture(String path) throws Exception {
        try (var in = ThumbnailIT.class.getResourceAsStream(path)) {
            return in.readAllBytes();
        }
    }

    private String imageFrame(String clientMsgId, String mediaId, int w, int h) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + family
                + "\",\"messageType\":\"IMAGE\",\"mediaId\":\"" + mediaId + "\",\"w\":" + w + ",\"h\":" + h + "}";
    }
}
