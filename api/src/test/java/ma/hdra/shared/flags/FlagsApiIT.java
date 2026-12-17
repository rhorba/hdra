package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;

import com.mongodb.client.model.Filters;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.support.StubJwt;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 5.1: a {@code platform-admin} manages flags over REST and every signed-in user reads the flags on for them.
 * Admin routes refuse a plain user (403) and an anonymous caller (401).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
@ExtendWith(OutputCaptureExtension.class)
class FlagsApiIT {

    static final AtomicInteger RUN = new AtomicInteger();

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    final JsonMapper json = JsonMapper.builder().build();

    String run;

    @BeforeEach
    void uniqueNames() {
        run = "fl" + RUN.incrementAndGet() + "-" + System.nanoTime() % 100_000;
    }

    static RequestPostProcessor admin() {
        return jwt().jwt(j -> j.subject("admin-amina")).authorities(new SimpleGrantedAuthority("ROLE_platform-admin"));
    }

    static RequestPostProcessor user(String id) {
        return jwt().jwt(j -> j.subject(id));
    }

    static String body(Object enabled, Object percent, List<String> allowUsers) {
        var parts = new ArrayList<String>();
        if (enabled != null) {
            parts.add("\"enabled\":" + enabled);
        }
        if (percent != null) {
            parts.add("\"percent\":" + percent);
        }
        if (allowUsers != null) {
            parts.add("\"allowUsers\":["
                    + String.join(
                            ",", allowUsers.stream().map(u -> "\"" + u + "\"").toList()) + "]");
        }
        return "{" + String.join(",", parts) + "}";
    }

    private int status(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request).andReturn().getResponse().getStatus();
    }

    private JsonNode okJson(MockHttpServletRequestBuilder request) throws Exception {
        var response = mvc.perform(request).andReturn().getResponse();
        assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(200);
        return json.readTree(response.getContentAsString());
    }

    private MockHttpServletRequestBuilder putFlag(String name, String body) {
        return put("/api/v1/admin/flags/" + name)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body);
    }

    private List<String> enabledFor(String userId) throws Exception {
        var flags = okJson(get("/api/v1/flags").with(user(userId))).get("flags");
        var names = new ArrayList<String>();
        flags.forEach(n -> names.add(n.asString()));
        return names;
    }

    // ---- access ----

    @Autowired
    @Qualifier("flagChanges")
    RedisMessageListenerContainer flagChanges;

    @Test
    void theAppSubscribesToFlagChanges() throws InterruptedException {
        long deadline = System.nanoTime() + 5_000_000_000L;
        while (!flagChanges.isListening() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        assertThat(flagChanges.isRunning()).isTrue();
        assertThat(flagChanges.isListening())
                .as("subscribed to " + RedisFlagChanges.CHANNEL)
                .isTrue();
    }

    @Test
    void aPlainUserIsForbiddenFromBothAdminRoutes() throws Exception {
        assertThat(status(get("/api/v1/admin/flags").with(user("youssef")))).isEqualTo(403);
        assertThat(status(putFlag(run + "-x", body(true, 10, List.of())).with(user("youssef"))))
                .isEqualTo(403);
        assertThat(mongo.getCollection(M011FeatureFlagsCollection.COLLECTION)
                        .find(Filters.eq("_id", run + "-x"))
                        .first())
                .isNull();
    }

    @Test
    void anAnonymousCallerIsUnauthorizedEverywhere() throws Exception {
        assertThat(status(get("/api/v1/admin/flags"))).isEqualTo(401);
        assertThat(status(putFlag(run + "-x", body(true, 10, List.of())))).isEqualTo(401);
        assertThat(status(get("/api/v1/flags"))).isEqualTo(401);
    }

    /** A real bearer token through the app's converter (no {@code jwt()} post-processor): realm roles decide. */
    @Test
    void aBearerTokenWithThePlatformAdminRealmRoleIsLetIn() throws Exception {
        assertThat(status(get("/api/v1/admin/flags").header("Authorization", "Bearer admin." + run + "-root")))
                .isEqualTo(200);
    }

    @Test
    void aBearerTokenWithoutTheRealmRoleIsForbidden() throws Exception {
        assertThat(status(get("/api/v1/admin/flags").header("Authorization", "Bearer user." + run + "-youssef")))
                .isEqualTo(403);
        assertThat(status(get("/api/v1/flags").header("Authorization", "Bearer user." + run + "-youssef")))
                .isEqualTo(200);
    }

    // ---- admin CRUD ----

    @Test
    void anAdminPutThenGetListsTheFlag() throws Exception {
        var before = Instant.now();
        var saved = okJson(putFlag(run + "-ai.summary", body(true, 30, List.of("youssef", "amina")))
                .with(admin()));

        assertThat(saved.get("name").asString()).isEqualTo(run + "-ai.summary");
        assertThat(saved.get("enabled").asBoolean()).isTrue();
        assertThat(saved.get("percent").asInt()).isEqualTo(30);
        assertThat(saved.get("allowUsers").toString()).isEqualTo("[\"amina\",\"youssef\"]");
        assertThat(Instant.parse(saved.get("updatedAt").asString())).isAfterOrEqualTo(before.minusSeconds(1));

        var all = okJson(get("/api/v1/admin/flags").with(admin()));
        assertThat(all.isArray()).isTrue();
        var names = new ArrayList<String>();
        all.forEach(f -> names.add(f.get("name").asString()));
        assertThat(names).contains(run + "-ai.summary").isSorted();
        all.forEach(f -> {
            if (f.get("name").asString().equals(run + "-ai.summary")) {
                assertThat(f).isEqualTo(saved);
            }
        });
    }

    @Test
    void aPutIsLoggedWithTheAdminsSubject(CapturedOutput output) throws Exception {
        okJson(putFlag(run + "-audit", body(true, 5, List.of("someone"))).with(admin()));

        assertThat(output)
                .contains("Flag saved: name=" + run + "-audit enabled=true percent=5 allowUsers=1 by=admin-amina");
    }

    @Test
    void aSecondPutReplacesTheFlag() throws Exception {
        okJson(putFlag(run + "-swap", body(true, 30, List.of("amina"))).with(admin()));
        var saved = okJson(putFlag(run + "-swap", body(false, 0, null)).with(admin()));

        assertThat(saved.get("enabled").asBoolean()).isFalse();
        assertThat(saved.get("allowUsers").size())
                .as("null allowUsers means none")
                .isZero();
        assertThat(mongo.getCollection(M011FeatureFlagsCollection.COLLECTION)
                        .countDocuments(Filters.eq("_id", run + "-swap")))
                .isEqualTo(1);
    }

    @Test
    void percentIsStoredAsABsonInt() throws Exception {
        okJson(putFlag(run + "-int", body(true, 42, List.of())).with(admin()));

        Document raw = mongo.getCollection(M011FeatureFlagsCollection.COLLECTION)
                .find(Filters.eq("_id", run + "-int"))
                .first();
        assertThat(raw).isNotNull();
        assertThat(raw.get("percent")).isInstanceOf(Integer.class).isEqualTo(42);
        assertThat(raw.get("updatedAt")).isInstanceOf(java.util.Date.class);
    }

    // ---- validation ----

    @Test
    void anInvalidPutIsAProblem400AndSavesNothing() throws Exception {
        var bad = List.of(
                putFlag("Bad_Name", body(true, 10, List.of())),
                putFlag("-" + run, body(true, 10, List.of())),
                putFlag("a".repeat(65), body(true, 10, List.of())),
                putFlag(run + "-v", body(true, 101, List.of())),
                putFlag(run + "-v", body(true, -1, List.of())),
                putFlag(run + "-v", body(true, null, List.of())),
                putFlag(run + "-v", body(null, 10, List.of())),
                putFlag(run + "-v", body(true, 10, List.of(" "))),
                putFlag(run + "-v", body(true, 10, List.of("u".repeat(201)))),
                putFlag(
                        run + "-v",
                        body(
                                true,
                                10,
                                IntStream.range(0, 1001).mapToObj(i -> "u" + i).toList())));
        for (var request : bad) {
            var response = mvc.perform(request.with(admin())).andReturn().getResponse();
            assertThat(response.getStatus()).as(response.getContentAsString()).isEqualTo(400);
            assertThat(response.getContentType()).startsWith("application/problem+json");
        }
        assertThat(mongo.getCollection(M011FeatureFlagsCollection.COLLECTION)
                        .countDocuments(Filters.eq("_id", run + "-v")))
                .isZero();
    }

    @Test
    void theLimitsThemselvesAreAccepted() throws Exception {
        var name = (run + "-" + "a".repeat(64)).substring(0, 64);
        okJson(putFlag(
                        name,
                        body(
                                true,
                                100,
                                IntStream.range(0, 1000).mapToObj(i -> "u" + i).toList()))
                .with(admin()));
        okJson(putFlag(run + "-zero", body(true, 0, List.of("u".repeat(200)))).with(admin()));
    }

    // ---- per-user evaluation ----

    @Test
    void userFlagsReflectAPutImmediately() throws Exception {
        var allow = run + "-allow";
        var everyone = run + "-everyone";
        var nobody = run + "-nobody";
        var off = run + "-off";
        var amina = run + "-amina";
        var youssef = run + "-youssef";
        assertThat(enabledFor(amina)).doesNotContain(allow, everyone); // prime the cache before the changes

        okJson(putFlag(allow, body(true, 0, List.of(amina))).with(admin()));
        okJson(putFlag(everyone, body(true, 100, List.of())).with(admin()));
        okJson(putFlag(nobody, body(true, 0, List.of())).with(admin()));
        okJson(putFlag(off, body(false, 100, List.of(amina))).with(admin()));

        assertThat(enabledFor(amina)).contains(allow, everyone).doesNotContain(nobody, off);
        assertThat(enabledFor(youssef)).contains(everyone).doesNotContain(allow, nobody, off);
        assertThat(enabledFor(amina)).isSorted();

        okJson(putFlag(everyone, body(true, 0, List.of())).with(admin()));
        assertThat(enabledFor(youssef)).doesNotContain(everyone);
    }
}
