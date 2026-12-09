package ma.hdra.presence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Story 2.3: who of a conversation's other members is online, and when the others were last seen; members only. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@Import({TestcontainersConfiguration.class, StubJwt.class})
class PresenceApiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    ConversationService conversations;

    @Autowired
    StringRedisTemplate redis;

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();

    @Autowired
    MongoTemplate mongo;

    /** Story 3.0: only users who have signed in can be put in a conversation. */
    @BeforeEach
    void knownUsers() {
        KnownUsers.register(
                mongo,
                "p-amina",
                "p-youssef",
                "p-salma",
                "q-amina",
                "q-youssef",
                "v-amina",
                "v-youssef",
                "r-amina",
                "r-youssef",
                "s-amina",
                "s-youssef",
                "t-amina",
                "t-youssef",
                "t-salma");
    }

    @Test
    void aConnectedMemberIsOnlineAndOneWhoNeverConnectedHasNoLastSeen() throws Exception {
        var family = conversations
                .createGroup("p-amina", "Family", List.of("p-youssef", "p-salma"))
                .id();
        var youssef = connect("p-youssef", "laptop");

        var members = members(presence("p-amina", family).andExpect(status().isOk()));

        assertThat(members).hasSize(2); // the caller is not listed
        var youssefStatus = member(members, "p-youssef");
        assertThat(youssefStatus.get("online").asBoolean()).isTrue();
        assertThat(youssefStatus.get("lastSeenAt").isNull()).isFalse();
        var salma = member(members, "p-salma");
        assertThat(salma.get("online").asBoolean()).isFalse();
        assertThat(salma.get("lastSeenAt").isNull()).isTrue();
        youssef.close();
    }

    @Test
    void aMemberWhoseLastDeviceClosedIsOfflineAndLastSeenAtTheClose() throws Exception {
        var chat =
                conversations.startDirect("q-amina", "q-youssef").conversation().id();
        var phone = connect("q-youssef", "phone");
        var laptop = connect("q-youssef", "laptop");

        phone.close();
        awaitRouteGone("q-youssef", "phone");
        assertThat(member(members(presence("q-amina", chat)), "q-youssef")
                        .get("online")
                        .asBoolean())
                .as("still online on the laptop")
                .isTrue();

        // Truncated: Redis keeps milliseconds. Auth stamped last seen earlier, so only the close can reach this.
        var closing = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS);
        laptop.close();
        awaitRouteGone("q-youssef", "laptop");
        var youssef = member(members(presence("q-amina", chat)), "q-youssef");
        assertThat(youssef.get("online").asBoolean()).isFalse();
        var lastSeen = Instant.parse(youssef.get("lastSeenAt").asString());
        assertThat(lastSeen).isBetween(closing, Instant.now());
    }

    @Test
    void aDeviceWhoseRouteExpiredIsOfflineEvenBeforeRedisReclaimsIt() throws Exception {
        var chat =
                conversations.startDirect("v-amina", "v-youssef").conversation().id();
        var youssef = connect("v-youssef", "laptop");

        // As if the node died: no ping refreshes the route, and it lapses.
        redis.execute((org.springframework.data.redis.core.RedisCallback<Object>) c -> c.execute(
                "HPEXPIRE", bytes("route:v-youssef"), bytes("1"), bytes("FIELDS"), bytes("1"), bytes("laptop")));
        Thread.sleep(20);

        assertThat(member(members(presence("v-amina", chat)), "v-youssef")
                        .get("online")
                        .asBoolean())
                .isFalse();
        youssef.close();
    }

    @Test
    void nonMembersAndUnknownOrMalformedIdsGet404() throws Exception {
        var chat =
                conversations.startDirect("r-amina", "r-youssef").conversation().id();

        presence("r-stranger", chat).andExpect(status().isNotFound());
        presence("r-amina", new ObjectId().toHexString()).andExpect(status().isNotFound());
        presence("r-amina", "not-an-id").andExpect(status().isNotFound());
    }

    @Test
    void requiresAToken() throws Exception {
        var chat =
                conversations.startDirect("s-amina", "s-youssef").conversation().id();

        mvc.perform(get("/api/v1/conversations/" + chat + "/presence")).andExpect(status().isUnauthorized());
    }

    @Test
    void aRemovedMemberNoLongerSeesTheOthers() throws Exception {
        var family = conversations
                .createGroup("t-amina", "Family", List.of("t-youssef", "t-salma"))
                .id();
        presence("t-youssef", family).andExpect(status().isOk()).andExpect(jsonPath("$.members", hasSize(2)));

        conversations.changeMembers("t-amina", family, List.of(), List.of("t-youssef"));

        presence("t-youssef", family).andExpect(status().isNotFound());
        presence("t-amina", family).andExpect(status().isOk()).andExpect(jsonPath("$.members", hasSize(1)));
    }

    private ResultActions presence(String userId, String conversationId) throws Exception {
        return mvc.perform(
                get("/api/v1/conversations/" + conversationId + "/presence").with(jwt().jwt(j -> j.subject(userId))));
    }

    private JsonNode members(ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString())
                .get("members");
    }

    private static JsonNode member(JsonNode members, String userId) {
        for (var m : members) {
            if (m.get("userId").asString().equals(userId)) {
                return m;
            }
        }
        throw new AssertionError(userId + " not listed in " + members);
    }

    private static byte[] bytes(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Authenticated, and its route written: the gateway answers before the route write. */
    private WsClient connect(String userId, String deviceId) throws Exception {
        var client = WsClient.authenticated(port, userId, deviceId);
        await(() -> redis.opsForHash().get("route:" + userId, deviceId) != null);
        return client;
    }

    private void awaitRouteGone(String userId, String deviceId) throws InterruptedException {
        await(() -> redis.opsForHash().get("route:" + userId, deviceId) == null);
    }

    private static void await(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime()).as("condition not met in time").isLessThan(deadline);
            Thread.sleep(20);
        }
    }
}
