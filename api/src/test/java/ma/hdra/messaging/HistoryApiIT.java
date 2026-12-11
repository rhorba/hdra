package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.jayway.jsonpath.JsonPath;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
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
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(mongo, "amina", "youssef", "salma", "karim");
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
        assertThat(seen)
                .hasSize(120)
                .isSortedAccordingTo(Comparator.reverseOrder())
                .doesNotHaveDuplicates();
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

    @Test
    void aLateJoinersFullPageThatReachesTheirCutoffEndsWithoutANextCursor() throws Exception {
        send("amina", "m-1", "before karim");
        send("amina", "m-2", "before karim too");
        conversations.changeMembers("amina", family, List.of("karim"), List.of());
        send("amina", "m-3", "after");
        send("amina", "m-4", "after too");

        history("karim", family, "?limit=2")
                .andExpect(jsonPath("$.messages[*].seq", contains(4, 3)))
                .andExpect(jsonPath("$.nextBeforeSeq").value(nullValue()));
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

    @Test
    void theUnreadableBodyLogLineCarriesIdsButNeverTheBody() throws Exception {
        send("amina", "m-1", "the secret words");
        byte[] ciphertext = storedBody(family, 1);
        tamper(family, 1);
        var logger = (Logger) LoggerFactory.getLogger(MessageHistoryService.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            history("youssef", family, "").andExpect(status().isOk());
        } finally {
            logger.detachAppender(appender);
        }

        assertThat(appender.list).singleElement().satisfies(event -> {
            String line = event.getFormattedMessage();
            assertThat(line)
                    .contains("conversationId=" + family)
                    .contains("seq=1")
                    .contains("keyVersion=1");
            assertThat(line).doesNotContain("the secret words");
            assertThat(line).doesNotContain(Arrays.toString(ciphertext));
            assertThat(event.getThrowableProxy()).isNull();
        });
    }

    @Test
    void aBodyTooShortToBeSealedIsUnreadableNotAServerError() throws Exception {
        send("amina", "m-1", "intact");
        send("amina", "m-2", "will be truncated");
        setBody(family, 2, new Document("$set", new Document("bodyEnc", new Binary(new byte[5]))));

        history("youssef", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].unreadable").value(true))
                .andExpect(jsonPath("$.messages[1].body").value("intact"));
    }

    @Test
    void aKeyVersionStoredAsInt64StillOpens() throws Exception {
        send("amina", "m-1", "written by hand");
        setBody(family, 1, new Document("$set", new Document("keyVersion", 1L)));

        history("youssef", family, "").andExpect(jsonPath("$.messages[0].body").value("written by hand"));
    }

    @Test
    void aMessageMissingItsBodyOrKeyVersionIsUnreadableNotAServerError() throws Exception {
        send("amina", "m-1", "no body");
        send("amina", "m-2", "no key version");
        setBody(family, 1, new Document("$unset", new Document("bodyEnc", "")));
        setBody(family, 2, new Document("$unset", new Document("keyVersion", "")));

        history("youssef", family, "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[*].unreadable", contains(true, true)));
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private void send(String userId, String clientMsgId, String body) {
        assertThat(sender.send(userId, "phone", family, clientMsgId, new Content.Text(body)))
                .isInstanceOf(Result.Ack.class);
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
        byte[] body = storedBody(id, seq);
        body[body.length - 1] ^= 1; // flips a bit of the GCM tag
        setBody(id, seq, new Document("$set", new Document("bodyEnc", new Binary(body))));
    }

    private byte[] storedBody(String id, long seq) {
        return mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(id)).append("seq", seq))
                .first()
                .get("bodyEnc", Binary.class)
                .getData();
    }

    private void setBody(String id, long seq, Document update) {
        mongo.getCollection("messages")
                .updateOne(new Document("conversationId", new ObjectId(id)).append("seq", seq), update);
    }
}
