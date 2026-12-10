package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Story 1.2: create direct and group conversations, list my conversations (system design §REST, security §4). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ConversationsApiIT {

    static final String URL = "/api/v1/conversations";
    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @BeforeEach
    void emptyConversations() {
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(mongo, "amina", "youssef", "salma", "peer-0", "peer-1", "peer-2");
        KnownUsers.register(mongo, users(256));
        mongo.getCollection("conversations").deleteMany(new Document());
    }

    // --- POST DIRECT ----------------------------------------------------------------------------------------------
    @Test
    void createsADirectConversationWithBothUsersAsMembers() throws Exception {
        createDirect("amina", "youssef")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").isString())
                .andExpect(jsonPath("$.type").value("DIRECT"))
                .andExpect(jsonPath("$.lastSeq").value(0))
                .andExpect(jsonPath("$.updatedAt").isString())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "youssef")))
                .andExpect(jsonPath("$.members[*].role", containsInAnyOrder("MEMBER", "MEMBER")));
    }

    @Test
    void startingAnExistingDirectConversationFromEitherSideReturnsIt() throws Exception {
        String id = idOf(createDirect("amina", "youssef").andExpect(status().isCreated()));

        createDirect("amina", "youssef")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
        createDirect("youssef", "amina")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
        assertThat(mongo.getCollection("conversations").countDocuments()).isEqualTo(1);
    }

    @Test
    void bothUsersStartingTheSameDirectConversationAtOnceGetOneConversation() throws Exception {
        int clicks = 8;
        var start = new CountDownLatch(1);
        List<Future<String>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < clicks; i++) {
                boolean fromAmina = i % 2 == 0;
                results.add(pool.submit(() -> {
                    start.await();
                    var r = fromAmina ? createDirect("amina", "youssef") : createDirect("youssef", "amina");
                    int code = r.andReturn().getResponse().getStatus();
                    assertThat(code).isIn(200, 201);
                    return idOf(r);
                }));
            }
            start.countDown();
            Set<String> ids = new HashSet<>();
            for (var f : results) {
                ids.add(f.get());
            }
            assertThat(ids).hasSize(1);
        }
        assertThat(mongo.getCollection("conversations").countDocuments()).isEqualTo(1);
    }

    @Test
    void rejectsADirectConversationWithYourself() throws Exception {
        createDirect("amina", "amina")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void rejectsADirectConversationWithoutAPeer() throws Exception {
        create("amina", "{\"type\":\"DIRECT\"}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void rejectsADirectConversationWithSomeoneWhoNeverSignedIn() throws Exception {
        createDirect("amina", "ghost")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                .andExpect(jsonPath("$.detail").value("Unknown users: ghost."));
        assertThat(mongo.getCollection("conversations").countDocuments()).isZero();
    }

    @Test
    void membersCarryTheirDirectoryNameOrTheirIdWhenUnknown() throws Exception {
        mongo.getCollection("users")
                .updateOne(new Document("_id", "youssef"), new Document("$set", new Document("name", "Youssef T")));
        String id = idOf(createDirect("amina", "youssef")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.members[?(@.userId=='youssef')].name").value("Youssef T")));

        mongo.getCollection("users").deleteOne(new Document("_id", "youssef"));
        mvc.perform(get(URL).with(as("amina")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id))
                .andExpect(jsonPath("$[0].members[?(@.userId=='youssef')].name").value("youssef"))
                .andExpect(jsonPath("$[0].members[?(@.userId=='amina')].name").value("amina"));
    }

    @Test
    void anExistingDirectConversationIsReturnedEvenIfThePeerIsNoLongerKnown() throws Exception {
        String id = idOf(createDirect("amina", "youssef").andExpect(status().isCreated()));
        mongo.getCollection("users").deleteOne(new Document("_id", "youssef"));

        createDirect("amina", "youssef")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id));
    }

    @Test
    void rejectsAGroupWithAnyoneWhoNeverSignedInAndCreatesNothing() throws Exception {
        createGroup("amina", "Family", List.of("youssef", "ghost-1", "salma", "ghost-2"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown users: ghost-1, ghost-2."));

        var ghosts = IntStream.range(0, 12).mapToObj(i -> "ghost-" + i).toList();
        createGroup("amina", "Family", ghosts)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.endsWith("ghost-9 and 2 more.")));
        assertThat(mongo.getCollection("conversations").countDocuments()).isZero();
    }

    @Test
    void rejectsUserIdsThatCouldForgeADirectKey() throws Exception {
        createDirect("amina", "youssef|salma").andExpect(status().isBadRequest());
        createGroup("amina", "Family", List.of("youssef", "bad id")).andExpect(status().isBadRequest());
    }

    // --- POST GROUP -----------------------------------------------------------------------------------------------

    @Test
    void createsAGroupWithTheCreatorAsAdmin() throws Exception {
        createGroup("amina", "  Family  ", List.of("youssef", "salma"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("GROUP"))
                .andExpect(jsonPath("$.title").value("Family"))
                .andExpect(jsonPath("$.members", hasSize(3)))
                .andExpect(jsonPath("$.members[?(@.userId=='amina')].role").value("ADMIN"))
                .andExpect(jsonPath("$.members[?(@.userId=='youssef')].role").value("MEMBER"))
                .andExpect(jsonPath("$.members[?(@.userId=='salma')].role").value("MEMBER"));
    }

    @Test
    void ignoresDuplicateMemberIdsAndTheCreatorInTheMemberList() throws Exception {
        createGroup("amina", "Family", List.of("youssef", "youssef", "amina"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "youssef")));
    }

    @Test
    void acceptsAGroupOf256AndRejects257() throws Exception {
        createGroup("amina", "Big", users(255)).andExpect(status().isCreated());

        createGroup("amina", "Too big", users(256))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void rejectsAGroupWithoutATitle() throws Exception {
        createGroup("amina", "   ", List.of("youssef")).andExpect(status().isBadRequest());
        create("amina", "{\"type\":\"GROUP\",\"memberIds\":[\"youssef\"]}").andExpect(status().isBadRequest());
    }

    @Test
    void rejectsATitleLongerThan100Characters() throws Exception {
        createGroup("amina", "x".repeat(101), List.of("youssef")).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAGroupWithNoOtherMember() throws Exception {
        createGroup("amina", "Alone", List.of("amina")).andExpect(status().isBadRequest());
        createGroup("amina", "Alone", List.of()).andExpect(status().isBadRequest());
    }

    @Test
    void rejectsAnUnknownConversationType() throws Exception {
        create("amina", "{\"type\":\"CHANNEL\",\"peerId\":\"youssef\"}")
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    // --- GET list -------------------------------------------------------------------------------------------------

    @Test
    void listsOnlyMyConversationsMostRecentFirst() throws Exception {
        String older = idOf(createDirect("amina", "youssef"));
        String newer = idOf(createGroup("amina", "Family", List.of("salma")));
        idOf(createDirect("youssef", "salma"));
        touch(older, "2026-01-01T00:00:00Z");
        touch(newer, "2026-02-01T00:00:00Z");

        list("amina")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].id").value(newer))
                .andExpect(jsonPath("$[1].id").value(older));
    }

    @Test
    void aUserWithNoConversationsGetsAnEmptyList() throws Exception {
        createDirect("amina", "youssef");

        list("stranger").andExpect(status().isOk()).andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void listHonoursTheLimit() throws Exception {
        for (int i = 0; i < 3; i++) {
            createDirect("amina", "peer-" + i);
        }

        mvc.perform(get(URL).param("limit", "2").with(as("amina")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)));
    }

    @Test
    void rejectsALimitOutside1To100() throws Exception {
        mvc.perform(get(URL).param("limit", "0").with(as("amina"))).andExpect(status().isBadRequest());
        mvc.perform(get(URL).param("limit", "101").with(as("amina"))).andExpect(status().isBadRequest());
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private ResultActions createDirect(String me, String peer) throws Exception {
        return create(me, "{\"type\":\"DIRECT\",\"peerId\":\"" + peer + "\"}");
    }

    private ResultActions createGroup(String me, String title, List<String> memberIds) throws Exception {
        String ids = String.join("\",\"", memberIds);
        String array = memberIds.isEmpty() ? "[]" : "[\"" + ids + "\"]";
        return create(me, "{\"type\":\"GROUP\",\"title\":\"" + title + "\",\"memberIds\":" + array + "}");
    }

    private ResultActions create(String me, String json) throws Exception {
        MockHttpServletRequestBuilder req =
                post(URL).with(as(me)).contentType(MediaType.APPLICATION_JSON).content(json);
        return mvc.perform(req);
    }

    private ResultActions list(String me) throws Exception {
        return mvc.perform(get(URL).with(as(me)));
    }

    static org.springframework.test.web.servlet.request.RequestPostProcessor as(String userId) {
        return jwt().jwt(j -> j.subject(userId));
    }

    static String idOf(ResultActions r) throws Exception {
        return JsonPath.read(r.andReturn().getResponse().getContentAsString(), "$.id");
    }

    private void touch(String id, String instant) {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(id)),
                        new Document("$set", new Document("updatedAt", Date.from(Instant.parse(instant)))));
    }

    private static List<String> users(int n) {
        return IntStream.range(0, n).mapToObj(i -> "user-" + i).toList();
    }
}
