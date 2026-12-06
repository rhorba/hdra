package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Story 1.5: history pages newest first, members only, only what was sent after the caller joined (database doc §3.6,
 * system design §REST, security doc §1).
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class HistoryApiIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    String family;

    @BeforeEach
    void familyGroup() {
        mongo.getCollection("messages").deleteMany(new Document());
        mongo.getCollection("conversations").deleteMany(new Document());
        family = conversations
                .createGroup("amina", "Family", List.of("youssef", "salma"))
                .id();
    }

    // --- pages ----------------------------------------------------------------------------------------------------

    @Test
    void returnsTheNewestMessagesFirstWithTheirDecryptedBodies() throws Exception {
        send("amina", "m-1", "salam");
        send("youssef", "m-2", "labas?");

        history("salma", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].seq", contains(2, 1)))
                .andExpect(jsonPath("$.messages[0].senderId").value("youssef"))
                .andExpect(jsonPath("$.messages[0].clientMsgId").value("m-2"))
                .andExpect(jsonPath("$.messages[0].type").value("TEXT"))
                .andExpect(jsonPath("$.messages[0].body").value("labas?"))
                .andExpect(jsonPath("$.messages[0].unreadable").value(false))
                .andExpect(jsonPath("$.messages[0].createdAt").isNotEmpty())
                .andExpect(jsonPath("$.messages[1].body").value("salam"))
                .andExpect(jsonPath("$.nextBeforeSeq").value(nullValue()));
    }

    @Test
    void pagesBackwardsThroughTheWholeConversationInStrictlyFallingSeqOrder() throws Exception {
        for (int i = 1; i <= 120; i++) {
            send("amina", "m-" + i, "message " + i);
        }

        List<Integer> seen = new ArrayList<>();
        List<Integer> pageSizes = new ArrayList<>();
        String query = "?limit=50";
        while (query != null) {
            String json = history("youssef", family, query)
                    .andExpect(status().isOk())
                    .andReturn()
                    .getResponse()
                    .getContentAsString();
            List<Integer> seqs = JsonPath.read(json, "$.messages[*].seq");
            pageSizes.add(seqs.size());
            seen.addAll(seqs);
            Integer next = JsonPath.read(json, "$.nextBeforeSeq");
            query = next == null ? null : "?limit=50&beforeSeq=" + next;
        }

        assertThat(pageSizes).containsExactly(50, 50, 20);
        assertThat(seen).hasSize(120).isSortedAccordingTo((a, b) -> b - a).doesNotHaveDuplicates();
        assertThat(seen.getFirst()).isEqualTo(120);
        assertThat(seen.getLast()).isEqualTo(1);
    }

    @Test
    void beforeSeqIsExclusive() throws Exception {
        for (int i = 1; i <= 5; i++) {
            send("amina", "m-" + i, "message " + i);
        }

        history("youssef", family, "?beforeSeq=4")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].seq", contains(3, 2, 1)));
    }

    @Test
    void aGapInSeqIsSkippedNotReported() throws Exception {
        send("amina", "m-1", "one");
        burnSeq(family); // seq 2: an insert that failed after the increment (database doc §3.5)
        send("amina", "m-3", "three");

        history("youssef", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].seq", contains(3, 1)));
    }

    @Test
    void anEmptyConversationHasAnEmptyPage() throws Exception {
        history("amina", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages", hasSize(0)))
                .andExpect(jsonPath("$.nextBeforeSeq").value(nullValue()));
    }

    @Test
    void aFullLastPageStillEndsWithoutANextCursor() throws Exception {
        for (int i = 1; i <= 3; i++) {
            send("amina", "m-" + i, "message " + i);
        }

        // The page holds seq 3..1: nothing can be older, so there is no next page to ask for.
        history("youssef", family, "?limit=3")
                .andExpect(jsonPath("$.messages", hasSize(3)))
                .andExpect(jsonPath("$.nextBeforeSeq").value(nullValue()));
    }

    // --- join cutoff ------------------------------------------------------------------------------------------------

    @Test
    void aMemberAddedLaterSeesOnlyWhatWasSentAfterTheyJoined() throws Exception {
        send("amina", "m-1", "before karim");
        send("amina", "m-2", "still before karim");
        conversations.changeMembers("amina", family, List.of("karim"), List.of());
        send("youssef", "m-3", "welcome karim");

        history("karim", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].seq", contains(3)))
                .andExpect(jsonPath("$.nextBeforeSeq").value(nullValue()));
        // The earlier members still see everything.
        history("youssef", family, "").andExpect(jsonPath("$.messages[*].seq", contains(3, 2, 1)));
    }

    @Test
    void aMemberWhoLeftAndCameBackSeesOnlyWhatWasSentAfterRejoining() throws Exception {
        conversations.changeMembers("amina", family, List.of("karim"), List.of());
        send("amina", "m-1", "karim is here");
        conversations.changeMembers("karim", family, List.of(), List.of("karim"));
        send("amina", "m-2", "karim left");
        conversations.changeMembers("amina", family, List.of("karim"), List.of());
        send("amina", "m-3", "karim is back");

        history("karim", family, "").andExpect(jsonPath("$.messages[*].seq", contains(3)));
    }

    @Test
    void beforeSeqCannotReachBehindTheJoinCutoff() throws Exception {
        send("amina", "m-1", "before karim");
        conversations.changeMembers("amina", family, List.of("karim"), List.of());

        history("karim", family, "?beforeSeq=2")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages", hasSize(0)));
    }

    // --- access ---------------------------------------------------------------------------------------------------

    @Test
    void aNonMemberGetsNotFound() throws Exception {
        send("amina", "m-1", "family only");

        history("stranger", family, "").andExpect(status().isNotFound());
    }

    @Test
    void anUnknownOrMalformedIdGetsNotFound() throws Exception {
        history("amina", new ObjectId().toHexString(), "").andExpect(status().isNotFound());
        history("amina", "not-an-id", "").andExpect(status().isNotFound());
    }

    @Test
    void anUpperCaseIdReadsTheSameConversation() throws Exception {
        send("amina", "m-1", "salam");

        history("youssef", family.toUpperCase(), "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].body").value("salam"));
    }

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(get("/api/v1/conversations/{id}/messages", family)).andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsALimitOrBeforeSeqOutOfRange() throws Exception {
        history("amina", family, "?limit=0").andExpect(status().isBadRequest());
        history("amina", family, "?limit=101").andExpect(status().isBadRequest());
        history("amina", family, "?beforeSeq=0").andExpect(status().isBadRequest());
        history("amina", family, "?beforeSeq=abc").andExpect(status().isBadRequest());
    }

    // --- unreadable bodies ----------------------------------------------------------------------------------------

    @Test
    void aTamperedBodyIsMarkedUnreadableAndTheRestOfThePageIsServed() throws Exception {
        send("amina", "m-1", "intact");
        send("amina", "m-2", "tampered");
        send("amina", "m-3", "intact too");
        tamper(family, 2);

        history("youssef", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].seq", contains(3, 2, 1)))
                .andExpect(jsonPath("$.messages[1].body").value(nullValue()))
                .andExpect(jsonPath("$.messages[1].unreadable").value(true))
                .andExpect(jsonPath("$.messages[0].body").value("intact too"))
                .andExpect(jsonPath("$.messages[2].body").value("intact"));
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private void send(String userId, String clientMsgId, String body) {
        assertThat(sender.send(userId, "phone", family, clientMsgId, body)).isInstanceOf(Result.Ack.class);
    }

    private ResultActions history(String userId, String id, String query) throws Exception {
        return mvc.perform(
                get("/api/v1/conversations/" + id + "/messages" + query).with(as(userId)));
    }

    private void burnSeq(String id) {
        mongo.getCollection("conversations")
                .updateOne(new Document("_id", new ObjectId(id)), new Document("$inc", new Document("lastSeq", 1L)));
    }

    private void tamper(String id, long seq) {
        var filter = new Document("conversationId", new ObjectId(id)).append("seq", seq);
        byte[] body = mongo.getCollection("messages")
                .find(filter)
                .first()
                .get("bodyEnc", Binary.class)
                .getData();
        body[body.length - 1] ^= 1; // flips a bit of the GCM tag
        mongo.getCollection("messages")
                .updateOne(filter, new Document("$set", new Document("bodyEnc", new Binary(body))));
    }
}
