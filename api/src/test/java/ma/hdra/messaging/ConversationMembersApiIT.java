package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static ma.hdra.messaging.ConversationsApiIT.idOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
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

/** Story 1.2: group ADMINs manage members, any member can leave, a group always keeps an admin (security §4). */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class ConversationMembersApiIT {

    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    String family;

    @BeforeEach
    void familyGroupWithAminaAsAdmin() throws Exception {
        mongo.getCollection("conversations").deleteMany(new Document());
        // Story 3.0: only users who have signed in can be put in a conversation ("one-too-many" stays unknown).
        KnownUsers.register(mongo, "amina", "youssef", "salma", "karim", "stranger");
        KnownUsers.register(
                mongo, IntStream.range(0, 253).mapToObj(i -> "user-" + i).toList());
        family = group("amina", List.of("youssef", "salma"));
    }

    // --- admin changes --------------------------------------------------------------------------------------------

    @Test
    void anAdminAddsAMember() throws Exception {
        members("amina", family, "{\"add\":[\"karim\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(family))
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "youssef", "salma", "karim")))
                .andExpect(jsonPath("$.members[?(@.userId=='karim')].role").value("MEMBER"));
    }

    @Test
    void anAdminRemovesAMember() throws Exception {
        members("amina", family, "{\"remove\":[\"salma\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "youssef")));
    }

    @Test
    void anAdminAddsAndRemovesInOneRequest() throws Exception {
        members("amina", family, "{\"add\":[\"karim\"],\"remove\":[\"salma\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "youssef", "karim")));
    }

    @Test
    void addingAMemberTwiceOrRemovingANonMemberChangesNothing() throws Exception {
        members("amina", family, "{\"add\":[\"youssef\"],\"remove\":[\"nobody\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members", hasSize(3)));
    }

    @Test
    void memberChangesKeepOtherFieldsOnExistingMembers() throws Exception {
        // Receipts (story 2.2) keep lastReadSeq on the member subdocument; a member change must not drop it.
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)).append("members.userId", "youssef"),
                        new Document("$set", new Document("members.$.lastReadSeq", 7L)));

        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());

        Document youssef = memberDoc(family, "youssef");
        assertThat(youssef.getLong("lastReadSeq")).isEqualTo(7L);
    }

    // --- joinedSeq (story 1.5, database doc §2) --------------------------------------------------------------------

    @Test
    void theCreatorAndInitialMembersJoinAtSeqZero() {
        for (var userId : List.of("amina", "youssef", "salma")) {
            assertThat(memberDoc(family, userId).get("joinedSeq", Number.class).longValue())
                    .as(userId)
                    .isZero();
        }
    }

    @Test
    void anAddedMemberJoinsAtTheConversationsCurrentLastSeq() throws Exception {
        setLastSeq(family, 7);

        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());

        assertThat(memberDoc(family, "karim").getLong("joinedSeq")).isEqualTo(7L);
    }

    @Test
    void addingAMemberLeavesTheOtherMembersJoinedSeqAlone() throws Exception {
        setLastSeq(family, 7);

        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());

        assertThat(memberDoc(family, "youssef").get("joinedSeq", Number.class).longValue())
                .isZero();
    }

    @Test
    void aMemberRemovedAndAddedAgainGetsAFreshJoinedSeq() throws Exception {
        setLastSeq(family, 3);
        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());
        setLastSeq(family, 9);
        members("amina", family, "{\"remove\":[\"karim\"]}").andExpect(status().isOk());

        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());

        assertThat(memberDoc(family, "karim").getLong("joinedSeq")).isEqualTo(9L);
    }

    @Test
    void concurrentAdminChangesAreAllKept() throws Exception {
        int adds = 8;
        var start = new CountDownLatch(1);
        List<Future<Integer>> results = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < adds; i++) {
                String body = "{\"add\":[\"user-" + i + "\"]}";
                results.add(pool.submit(() -> {
                    start.await();
                    return members("amina", family, body)
                            .andReturn()
                            .getResponse()
                            .getStatus();
                }));
            }
            start.countDown();
            for (var r : results) {
                assertThat(r.get()).isEqualTo(200);
            }
        }

        list("amina").andExpect(jsonPath("$[0].members", hasSize(3 + adds)));
    }

    // --- leaving --------------------------------------------------------------------------------------------------

    @Test
    void aMemberLeavesAndNoLongerSeesTheGroup() throws Exception {
        members("youssef", family, "{\"remove\":[\"youssef\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("amina", "salma")));

        list("youssef").andExpect(jsonPath("$", hasSize(0)));
    }

    @Test
    void theOnlyAdminCannotLeave() throws Exception {
        members("amina", family, "{\"remove\":[\"amina\"]}")
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    @Test
    void anAdminCanLeaveWhenAnotherAdminRemains() throws Exception {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)).append("members.userId", "youssef"),
                        new Document("$set", new Document("members.$.role", "ADMIN")));

        members("amina", family, "{\"remove\":[\"amina\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[*].userId", containsInAnyOrder("youssef", "salma")));
    }

    @Test
    void aGroupCannotDropBelowTwoMembers() throws Exception {
        String pair = group("amina", List.of("youssef"));

        members("youssef", pair, "{\"remove\":[\"youssef\"]}").andExpect(status().isConflict());
    }

    @Test
    void aGroupCannotGrowPast256Members() throws Exception {
        List<String> many = IntStream.range(0, 253).mapToObj(i -> "user-" + i).toList();
        members("amina", family, "{\"add\":" + json(many) + "}").andExpect(status().isOk()); // 256 members

        members("amina", family, "{\"add\":[\"one-too-many\"]}")
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
    }

    // --- refusals -------------------------------------------------------------------------------------------------

    @Test
    void aMemberWhoIsNotAdminCannotAddOrRemoveOthers() throws Exception {
        members("youssef", family, "{\"add\":[\"karim\"]}")
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        members("youssef", family, "{\"remove\":[\"salma\"]}").andExpect(status().isForbidden());
    }

    @Test
    void aNonMemberGetsNotFound() throws Exception {
        members("stranger", family, "{\"remove\":[\"stranger\"]}")
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        members("stranger", family, "{\"add\":[\"stranger\"]}").andExpect(status().isNotFound());
    }

    @Test
    void anUnknownOrMalformedIdGetsNotFound() throws Exception {
        members("amina", new ObjectId().toHexString(), "{\"add\":[\"karim\"]}").andExpect(status().isNotFound());
        members("amina", "not-an-id", "{\"add\":[\"karim\"]}").andExpect(status().isNotFound());
    }

    @Test
    void directConversationMembersCannotChange() throws Exception {
        String direct = idOf(mvc.perform(post("/api/v1/conversations")
                .with(as("amina"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"DIRECT\",\"peerId\":\"youssef\"}")));

        members("amina", direct, "{\"add\":[\"karim\"]}").andExpect(status().isConflict());
    }

    @Test
    void rejectsAnEmptyChange() throws Exception {
        members("amina", family, "{}").andExpect(status().isBadRequest());
        members("amina", family, "{\"add\":[],\"remove\":[]}").andExpect(status().isBadRequest());
    }

    @Test
    void rejectsTheSameUserInAddAndRemove() throws Exception {
        members("amina", family, "{\"add\":[\"karim\"],\"remove\":[\"karim\"]}").andExpect(status().isBadRequest());
    }

    @Test
    void anAdminCannotAddSomeoneWhoNeverSignedIn() throws Exception {
        members("amina", family, "{\"add\":[\"karim\",\"ghost\"]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("Unknown users: ghost."));

        assertThat(memberIds(family)).containsExactlyInAnyOrder("amina", "youssef", "salma");
    }

    @Test
    void onlyTheGroupsAdminLearnsWhichIdsAreUnknown() throws Exception {
        members("youssef", family, "{\"add\":[\"ghost\"]}").andExpect(status().isForbidden());
        members("stranger", family, "{\"add\":[\"ghost\"]}").andExpect(status().isNotFound());
    }

    @Test
    void aMemberWhoWasNeverRecordedCanStillBeRemoved() throws Exception {
        mongo.getCollection("users").deleteOne(new Document("_id", "salma"));

        members("amina", family, "{\"remove\":[\"salma\"]}").andExpect(status().isOk());

        assertThat(memberIds(family)).containsExactlyInAnyOrder("amina", "youssef");
    }

    @Test
    void rejectsMalformedUserIds() throws Exception {
        members("amina", family, "{\"add\":[\"bad id\"]}").andExpect(status().isBadRequest());
    }

    // --- story 7.1: make an admin ---------------------------------------------------------------------------------

    @Test
    void anAdminMakesAMemberAnAdminAndTheirCursorsAndJoinPointStay() throws Exception {
        setLastSeq(family, 7);
        members("amina", family, "{\"add\":[\"karim\"]}").andExpect(status().isOk());
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)).append("members.userId", "karim"),
                        new Document(
                                "$set",
                                new Document("members.$.lastReadSeq", 9L).append("members.$.lastDeliveredSeq", 9L)));
        var before = memberDoc(family, "karim");

        makeAdmin("amina", family, "karim")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[?(@.userId=='karim')].role").value("ADMIN"))
                .andExpect(jsonPath("$.members[?(@.userId=='youssef')].role").value("MEMBER"));

        before.put("role", "ADMIN");
        assertThat(memberDoc(family, "karim")).isEqualTo(before);
    }

    @Test
    void makingAnAdminAgainChangesNothing() throws Exception {
        makeAdmin("amina", family, "youssef").andExpect(status().isOk());
        var before = conversationDoc(family);

        makeAdmin("amina", family, "youssef").andExpect(status().isOk());

        assertThat(conversationDoc(family)).isEqualTo(before);
    }

    @Test
    void theOnlyAdminHandsOverAndLeaves() throws Exception {
        members("amina", family, "{\"remove\":[\"amina\"]}").andExpect(status().isConflict());

        makeAdmin("amina", family, "salma").andExpect(status().isOk());

        members("amina", family, "{\"remove\":[\"amina\"]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members[?(@.userId=='salma')].role").value("ADMIN"))
                .andExpect(jsonPath("$.members", hasSize(2)));
    }

    @Test
    void aGroupFromBeforeMemberVersionsCanGetAnotherAdmin() throws Exception {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)),
                        new Document("$unset", new Document("membersVersion", "")));

        makeAdmin("amina", family, "youssef").andExpect(status().isOk());

        assertThat(conversationDoc(family).getLong("membersVersion")).isEqualTo(1L);
    }

    @Test
    void makingAnAdminIsRefusedToMembersForNonMembersAndInADirectChat() throws Exception {
        makeAdmin("youssef", family, "youssef")
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        // A plain member is refused before learning whether the target is in the group.
        makeAdmin("youssef", family, "karim").andExpect(status().isForbidden());
        makeAdmin("stranger", family, "stranger").andExpect(status().isNotFound());
        makeAdmin("amina", family, "karim").andExpect(status().isNotFound());
        String direct = idOf(mvc.perform(post("/api/v1/conversations")
                .with(as("amina"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"DIRECT\",\"peerId\":\"youssef\"}")));
        makeAdmin("amina", direct, "youssef").andExpect(status().isConflict());

        assertThat(memberDoc(family, "youssef").getString("role")).isEqualTo("MEMBER");
    }

    @Test
    void adminIsTheOnlyRoleToGive() throws Exception {
        for (var body : List.of("{\"role\":\"MEMBER\"}", "{\"role\":\"OWNER\"}", "{\"role\":null}", "{}")) {
            role("amina", family, "youssef", body).andExpect(status().isBadRequest());
        }
        role("amina", family, "bad id", "{\"role\":\"ADMIN\"}").andExpect(status().isBadRequest());
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private String group(String me, List<String> others) throws Exception {
        return idOf(mvc.perform(post("/api/v1/conversations")
                        .with(as(me))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"GROUP\",\"title\":\"Family\",\"memberIds\":" + json(others) + "}"))
                .andExpect(status().isCreated()));
    }

    private ResultActions members(String me, String id, String json) throws Exception {
        return mvc.perform(patch("/api/v1/conversations/{id}/members", id)
                .with(as(me))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private ResultActions makeAdmin(String me, String id, String userId) throws Exception {
        return role(me, id, userId, "{\"role\":\"ADMIN\"}");
    }

    private ResultActions role(String me, String id, String userId, String json) throws Exception {
        return mvc.perform(patch("/api/v1/conversations/{id}/members/{userId}", id, userId)
                .with(as(me))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private Document conversationDoc(String id) {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(id)))
                .first();
    }

    private ResultActions list(String me) throws Exception {
        return mvc.perform(get("/api/v1/conversations").with(as(me)));
    }

    /** Stands in for sends: only the seq counter matters to joinedSeq. */
    private void setLastSeq(String id, long lastSeq) {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(id)), new Document("$set", new Document("lastSeq", lastSeq)));
    }

    private List<String> memberIds(String id) {
        Document c = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(id)))
                .first();
        return c.getList("members", Document.class).stream()
                .map(m -> m.getString("userId"))
                .toList();
    }

    private Document memberDoc(String id, String userId) {
        Document c = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(id)))
                .first();
        return c.getList("members", Document.class).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow();
    }

    private static String json(List<String> ids) {
        return ids.isEmpty() ? "[]" : "[\"" + String.join("\",\"", ids) + "\"]";
    }
}
