package ma.hdra.users;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Story 3.0: every caller lands in the directory, and signed-in users find each other by name prefix. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class UsersApiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    UserDirectory directory;

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aRestCallRecordsTheCallerWithNameAndEmail() throws Exception {
        call("ud-amina", "Amina Ud", "amina@ud.test", "/api/v1/users?q=zz");

        var stored = mongo.getCollection("users")
                .find(new Document("_id", "ud-amina"))
                .first();
        assertThat(stored).isNotNull();
        assertThat(stored.getString("name")).isEqualTo("Amina Ud");
        assertThat(stored.getString("nameLower")).isEqualTo("amina ud");
        assertThat(stored.getString("email")).isEqualTo("amina@ud.test");
        assertThat(stored.getDate("createdAt")).isNotNull();
        assertThat(directory.unknown(List.of("ud-amina", "ud-ghost"))).containsExactly("ud-ghost");
    }

    @Test
    void aWebSocketAuthRecordsTheCaller() throws Exception {
        var client = WsClient.authenticated(port, "ud-ws-only", "phone");
        client.close();

        assertThat(directory.unknown(List.of("ud-ws-only"))).isEmpty();
        var stored = mongo.getCollection("users")
                .find(new Document("_id", "ud-ws-only"))
                .first();
        assertThat(stored.getString("name")).as("no name claim: the id").isEqualTo("ud-ws-only");
    }

    @Test
    void searchFindsByCaseInsensitivePrefixSortedByNameWithoutEmailOrTheCaller() throws Exception {
        call("se-1", "Salma Search", "s1@x.test", "/api/v1/users?q=zz");
        call("se-2", "salim searcher", null, "/api/v1/users?q=zz");
        call("se-3", "Youssef Search", null, "/api/v1/users?q=zz");

        var result =
                call("se-1", "Salma Search", "s1@x.test", "/api/v1/users?q=SAL").andExpect(status().isOk());

        var users = users(result);
        assertThat(ids(users))
                .as("caller excluded, others by name")
                .contains("se-2")
                .doesNotContain("se-1", "se-3");
        var salim = users.get(ids(users).indexOf("se-2"));
        assertThat(salim.get("name").asString()).isEqualTo("salim searcher");
        assertThat(salim.has("email")).isFalse();
        assertThat(result.andReturn().getResponse().getContentAsString()).doesNotContain("@");
    }

    @Test
    void searchResultsAreOrderedByName() throws Exception {
        call("or-c", "Orzo Charlie", null, "/api/v1/users?q=zz");
        call("or-a", "Orzo alpha", null, "/api/v1/users?q=zz");
        call("or-b", "ORZO Bravo", null, "/api/v1/users?q=zz");

        var users = users(call("me-or", "Me", null, "/api/v1/users?q=orzo ").andExpect(status().isOk()));

        assertThat(ids(users)).containsExactly("or-a", "or-b", "or-c");
    }

    @Test
    void theQueryIsTextNotAPattern() throws Exception {
        call("rx-1", "Rx.Star*", null, "/api/v1/users?q=zz");
        call("rx-2", "RxAStar", null, "/api/v1/users?q=zz");

        var users = users(call("me-rx", "Me", null, "/api/v1/users?q=rx.").andExpect(status().isOk()));
        assertThat(ids(users)).containsExactly("rx-1");

        assertThat(ids(users(call("me-rx", "Me", null, "/api/v1/users?q=.*")))).isEmpty();
        assertThat(ids(users(call("me-rx", "Me", null, "/api/v1/users?q=rx.star\\E*"))))
                .isEmpty();
    }

    @Test
    void limitCapsTheResults() throws Exception {
        for (int i = 0; i < 22; i++) {
            call("lim-" + i, "Limit User " + (char) ('a' + i), null, "/api/v1/users?q=zz");
        }

        call("me-lim", "Me", null, "/api/v1/users?q=limit")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users", hasSize(20)));
        call("me-lim", "Me", null, "/api/v1/users?q=limit&limit=3")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.users", hasSize(3)));
    }

    @Test
    void badQueriesAndLimitsAre400() throws Exception {
        String[][] cases = {
            {null, null},
            {"a", null},
            {"  a ", null},
            {"a".repeat(65), null},
            {"am", "0"},
            {"am", "21"},
            {"am", "many"}
        };
        for (var c : cases) {
            var request = get("/api/v1/users").with(jwt().jwt(j -> j.subject("me-bad")));
            if (c[0] != null) {
                request.param("q", c[0]);
            }
            if (c[1] != null) {
                request.param("limit", c[1]);
            }
            var response = mvc.perform(request).andReturn().getResponse();
            assertThat(response.getStatus()).as("q=%s limit=%s", c[0], c[1]).isEqualTo(400);
        }
    }

    @Test
    void theQuotedPrefixIsAnIndexRangeNotAScan() throws Exception {
        for (int i = 0; i < 30; i++) {
            call("ix-" + i, "Index Filler " + i, null, "/api/v1/users?q=zz");
        }
        call("ix-hit", "Ixq.Target", null, "/api/v1/users?q=zz");

        var explain = mongo.getCollection("users")
                .find(com.mongodb.client.model.Filters.and(
                        com.mongodb.client.model.Filters.regex(
                                "nameLower", "^" + java.util.regex.Pattern.quote("ixq.")),
                        com.mongodb.client.model.Filters.ne("_id", "me")))
                .sort(com.mongodb.client.model.Sorts.ascending("nameLower", "_id"))
                .explain(com.mongodb.ExplainVerbosity.EXECUTION_STATS);

        var stats = explain.get("executionStats", Document.class);
        assertThat(explain.toJson()).contains("nameLower_id");
        assertThat(stats.getInteger("nReturned")).isEqualTo(1);
        assertThat(stats.getInteger("totalKeysExamined"))
                .as("bounded to the prefix")
                .isLessThanOrEqualTo(2);
    }

    @Test
    void requiresAToken() throws Exception {
        mvc.perform(get("/api/v1/users?q=am")).andExpect(status().isUnauthorized());
    }

    @Test
    void theCollectionRejectsADocumentWithoutAName() {
        var users = mongo.getCollection("users");
        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                        () -> users.insertOne(new Document("_id", "bad").append("createdAt", new java.util.Date()))))
                .isNotNull();
    }

    private ResultActions call(String sub, String name, String email, String url) throws Exception {
        return mvc.perform(get(url).with(jwt().jwt(j -> {
            j.subject(sub);
            if (name != null) {
                j.claim("name", name);
            }
            if (email != null) {
                j.claim("email", email);
            }
        })));
    }

    private JsonNode users(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString())
                .get("users");
    }

    private static List<String> ids(JsonNode users) {
        var ids = new ArrayList<String>();
        users.forEach(u -> ids.add(u.get("id").asString()));
        return ids;
    }
}
