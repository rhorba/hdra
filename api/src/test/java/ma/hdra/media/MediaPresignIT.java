package ma.hdra.media;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.media.application.MediaProperties;
import ma.hdra.media.application.MediaStore;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.MockMvc;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.1: {@code POST /api/v1/media/presign} against a real SeaweedFS (ADR-8). The URL is checked by uploading to it
 * over real HTTP: the declared type and exact size succeed, anything else is refused by the store's signature check.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class MediaPresignIT {

    static final String JPEG = "image/jpeg";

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

    final JsonMapper json = JsonMapper.builder().build();
    final HttpClient http = HttpClient.newHttpClient();

    String family;

    @BeforeEach
    void familyGroup() {
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(mongo, "media-amina", "media-youssef", "media-stranger");
        family = conversations
                .createGroup("media-amina", "Family", List.of("media-youssef"))
                .id();
    }

    // --- a member presigns and uploads ----------------------------------------------------------------------------

    @Test
    void aMemberGetsATenMinutePutUrlBoundToTheConversationTypeAndSize() throws Exception {
        var before = Instant.now();
        var answer = presign("media-youssef", family, "image/png", 2048);

        assertThat(answer.getStatus()).isEqualTo(200);
        var body = json.readTree(answer.getContentAsString());
        var mediaId = body.get("mediaId").asString();
        assertThat(UUID.fromString(mediaId).version()).isEqualTo(4);
        assertThat(body.get("method").asString()).isEqualTo("PUT");
        assertThat(body.get("headers").properties()).hasSize(1);
        assertThat(body.get("headers").get("Content-Type").asString()).isEqualTo("image/png");
        assertThat(Instant.ofEpochMilli(body.get("expiresAt").asLong()))
                .isBetween(
                        before.plus(Duration.ofMinutes(10)).minusSeconds(1),
                        Instant.now().plus(Duration.ofMinutes(10)).plusSeconds(1));

        var url = URI.create(body.get("uploadUrl").asString());
        assertThat(url.getScheme() + "://" + url.getAuthority()).isEqualTo(properties.publicEndpoint());
        // Path-style: /{bucket}/media/{conversationId}/{mediaId}.
        assertThat(url.getPath()).isEqualTo("/" + properties.bucket() + "/media/" + family + "/" + mediaId);
        assertThat(url.getQuery())
                .contains("X-Amz-Expires=600")
                .containsPattern("X-Amz-SignedHeaders=[^&]*content-length")
                .containsPattern("X-Amz-SignedHeaders=[^&]*content-type");
    }

    @Test
    void anUploadOfTheDeclaredTypeAndExactSizeIsStored() throws Exception {
        var bytes = bytes(3000);
        var upload =
                json.readTree(presign("media-amina", family, JPEG, bytes.length).getContentAsString());

        var put = put(upload, JPEG, bytes);

        assertThat(put.statusCode()).as("store answer: %s", put.body()).isEqualTo(200);
        var stored = store.head(keyOf(upload));
        assertThat(stored).contains(new MediaStore.StoredObject(3000, JPEG));
    }

    @Test
    void anUploadWithAnotherContentTypeIsRefusedByTheStore() throws Exception {
        var bytes = bytes(100);
        var upload =
                json.readTree(presign("media-amina", family, JPEG, bytes.length).getContentAsString());

        var put = put(upload, "image/png", bytes);

        assertThat(put.statusCode()).isBetween(400, 499);
        assertThat(store.head(keyOf(upload))).isEmpty();
    }

    @Test
    void anUploadLongerOrShorterThanDeclaredIsRefusedByTheStore() throws Exception {
        var upload = json.readTree(presign("media-amina", family, JPEG, 100).getContentAsString());

        assertThat(put(upload, JPEG, bytes(101)).statusCode()).isBetween(400, 499);
        assertThat(put(upload, JPEG, bytes(99)).statusCode()).isBetween(400, 499);
        assertThat(store.head(keyOf(upload))).isEmpty();
    }

    @Test
    void theKeyUsesTheCanonicalIdWhateverCaseTheClientSent() throws Exception {
        var upload = json.readTree(
                presign("media-amina", family.toUpperCase(), JPEG, 1).getContentAsString());

        assertThat(URI.create(upload.get("uploadUrl").asString()).getPath())
                .isEqualTo("/" + properties.bucket() + "/media/" + family + "/"
                        + upload.get("mediaId").asString());
    }

    // --- the store port: head and presigned GET (used by the next tasks) -----------------------------------------

    @Test
    void headIsEmptyForAKeyWithNothingStored() {
        assertThat(store.head("media/" + family + "/" + UUID.randomUUID())).isEmpty();
    }

    @Test
    void aPresignedGetDownloadsWhatWasUploaded() throws Exception {
        var bytes = bytes(512);
        var upload = json.readTree(
                presign("media-amina", family, "image/webp", bytes.length).getContentAsString());
        assertThat(put(upload, "image/webp", bytes).statusCode()).isEqualTo(200);

        var get = store.presignGet(keyOf(upload), Duration.ofMinutes(10));
        var download =
                http.send(HttpRequest.newBuilder(get.url()).GET().build(), HttpResponse.BodyHandlers.ofByteArray());

        assertThat(download.statusCode()).isEqualTo(200);
        assertThat(download.body()).isEqualTo(bytes);
        assertThat(download.headers().firstValue("Content-Type")).contains("image/webp");
        assertThat(get.expiresAt()).isAfter(Instant.now().plus(Duration.ofMinutes(9)));
    }

    // --- refusals -------------------------------------------------------------------------------------------------

    @Test
    void aTypeOutsideTheListIsABadRequest() throws Exception {
        for (var mime : List.of("image/gif", "image/svg+xml", "application/pdf")) {
            assertProblem(presign("media-amina", family, mime, 10), 400);
        }
    }

    @Test
    void aSizeOfZeroNegativeOrOverFiveMegabytesIsABadRequest() throws Exception {
        for (var size : List.of(0L, -1L, 5_242_881L)) {
            assertProblem(presign("media-amina", family, JPEG, size), 400);
        }
        assertThat(presign("media-amina", family, JPEG, 5_242_880).getStatus()).isEqualTo(200);
    }

    @Test
    void missingFieldsOrBodyAreABadRequest() throws Exception {
        for (var body : List.of(
                "{\"mime\":\"image/jpeg\",\"size\":10}",
                "{\"conversationId\":\"" + family + "\",\"size\":10}",
                "{\"conversationId\":\"" + family + "\",\"mime\":\"image/jpeg\"}",
                "{}",
                "")) {
            assertProblem(presignRaw("media-amina", body), 400);
        }
    }

    @Test
    void aNonMemberAnUnknownIdAndAMalformedIdGetTheSame404() throws Exception {
        var answers = List.of(
                presign("media-stranger", family, JPEG, 10),
                presign("media-amina", new ObjectId().toHexString(), JPEG, 10),
                presign("media-amina", "not-an-id", JPEG, 10));

        for (var answer : answers) {
            assertProblem(answer, 404);
            assertThat(answer.getContentAsString()).doesNotContain("X-Amz").doesNotContain("uploadUrl");
        }
        assertThat(answers.stream().map(this::withoutInstance).distinct()).hasSize(1);
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private MockHttpServletResponse presign(String userId, String conversationId, String mime, long size)
            throws Exception {
        return presignRaw(
                userId,
                "{\"conversationId\":\"" + conversationId + "\",\"mime\":\"" + mime + "\",\"size\":" + size + "}");
    }

    private MockHttpServletResponse presignRaw(String userId, String body) throws Exception {
        return mvc.perform(post("/api/v1/media/presign")
                        .with(jwt().jwt(j -> j.subject(userId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andReturn()
                .getResponse();
    }

    private HttpResponse<String> put(JsonNode upload, String contentType, byte[] body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(upload.get("uploadUrl").asString()))
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String keyOf(JsonNode upload) {
        return "media/" + family + "/" + upload.get("mediaId").asString();
    }

    private void assertProblem(MockHttpServletResponse response, int status) throws Exception {
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(status);
        assertThat(response.getContentType()).isEqualTo(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        assertThat(json.readTree(response.getContentAsString()).get("status").asInt())
                .isEqualTo(status);
    }

    private String withoutInstance(MockHttpServletResponse response) {
        try {
            var node = (tools.jackson.databind.node.ObjectNode) json.readTree(response.getContentAsString());
            node.remove("instance");
            return response.getStatus() + " " + node;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static byte[] bytes(int length) {
        var bytes = new byte[length];
        Arrays.fill(bytes, (byte) 7);
        return bytes;
    }
}
