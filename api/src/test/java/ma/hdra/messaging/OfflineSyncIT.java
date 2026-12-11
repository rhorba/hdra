package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.LongStream;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 3.1, release gate 4 (test strategy): after time offline, sync from the client's cursors returns exactly what
 * was missed, in order, once, with the read state; system design §sync.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
class OfflineSyncIT {

    static final AtomicInteger RUN = new AtomicInteger();
    static final AtomicInteger BODY = new AtomicInteger();

    @Autowired
    MockMvc mvc;

    @Autowired
    MessageSender sender;

    @Autowired
    ReadCursors readCursors;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    final JsonMapper json = JsonMapper.builder().build();
    String run;

    @Test
    void releaseGate4ThirtyMessagesMissedOfflineComeBackExactlyOnceInOrder() throws Exception {
        var amina = user("amina");
        var youssef = user("youssef");
        var chat = conversations.startDirect(amina, youssef).conversation().id();
        sendMany(amina, chat, 5);
        var seen = only(sync(youssef, Map.of()));
        assertThat(seqs(seen)).containsExactly(1L, 2L, 3L, 4L, 5L);

        // Youssef goes offline; 30 more arrive.
        var bodies = sendMany(amina, chat, 30);
        var missed = only(sync(youssef, Map.of(chat, 5L)));

        assertThat(seqs(missed)).isEqualTo(LongStream.rangeClosed(6, 35).boxed().toList());
        var got = new ArrayList<String>();
        missed.get("messages").forEach(m -> got.add(m.get("body").asString()));
        assertThat(got).isEqualTo(bodies);
        assertThat(missed.get("lastSeq").asLong()).isEqualTo(35);
        assertThat(missed.get("hasMore").asBoolean()).isFalse();

        // Caught up: asking again returns the conversation with no messages, nothing twice.
        var again = sync(youssef, Map.of(chat, 35L));
        assertThat(again.get("hasMore").asBoolean()).isFalse();
        assertThat(only(again).get("messages")).isEmpty();
    }

    @Test
    void moreThanTwoHundredMissedComeInTwoCalls() throws Exception {
        var amina = user("amina");
        var youssef = user("youssef");
        var chat = conversations.startDirect(amina, youssef).conversation().id();
        sendMany(amina, chat, 230);

        var first = sync(youssef, Map.of(chat, 0L));
        assertThat(first.get("hasMore").asBoolean()).isTrue();
        assertThat(only(first).get("hasMore").asBoolean()).isTrue();
        assertThat(seqs(only(first)))
                .isEqualTo(LongStream.rangeClosed(1, 200).boxed().toList());

        var second = sync(youssef, Map.of(chat, 200L));
        assertThat(second.get("hasMore").asBoolean()).isFalse();
        assertThat(seqs(only(second)))
                .isEqualTo(LongStream.rangeClosed(201, 230).boxed().toList());
    }

    @Test
    void aMemberAddedLaterSyncsOnlyWhatCameAfterTheJoinWhateverTheCursor() throws Exception {
        var amina = user("amina");
        var youssef = user("youssef");
        var salma = user("salma");
        var family =
                conversations.createGroup(amina, "Family", List.of(youssef)).id();
        sendMany(amina, family, 3);
        conversations.changeMembers(amina, family, List.of(salma), List.of());
        sendMany(youssef, family, 2);

        assertThat(seqs(only(sync(salma, Map.of())))).containsExactly(4L, 5L);
        assertThat(seqs(only(sync(salma, Map.of(family, 0L))))).containsExactly(4L, 5L);
    }

    @Test
    void readStateCatchesUpOnTicksAndAcrossTheReadersDevices() throws Exception {
        var amina = user("amina");
        var youssef = user("youssef");
        var salma = user("salma");
        var family = conversations
                .createGroup(amina, "Family", List.of(youssef, salma))
                .id();
        sendMany(amina, family, 4);
        readCursors.advance(family, youssef, 4, ReadCursors.Kind.READ);
        readCursors.advance(family, salma, 2, ReadCursors.Kind.DELIVERED);

        // Amina was offline when the receipts came: her sync carries the ticks.
        var forAmina = only(sync(amina, Map.of(family, 4L)));
        assertThat(forAmina.get("messages")).isEmpty();
        var others = forAmina.get("readState").get("members");
        assertThat(others).hasSize(2);
        assertThat(cursor(others, youssef, "lastDeliveredSeq")).isEqualTo(4L);
        assertThat(cursor(others, youssef, "lastReadSeq")).isEqualTo(4L);
        assertThat(cursor(others, salma, "lastDeliveredSeq")).isEqualTo(2L);
        assertThat(cursor(others, salma, "lastReadSeq")).isNull();
        assertThat(forAmina.get("readState").get("myLastReadSeq").isNull()).isTrue();

        // Youssef's other device learns he already read up to 4, so it shows nothing unread.
        var forYoussef = only(sync(youssef, Map.of(family, 4L)));
        assertThat(forYoussef.get("readState").get("myLastReadSeq").asLong()).isEqualTo(4L);
    }

    @Test
    void anUnreadableBodyIsFlaggedAndTheOthersStillArrive() throws Exception {
        var amina = user("amina");
        var youssef = user("youssef");
        var chat = conversations.startDirect(amina, youssef).conversation().id();
        var bodies = sendMany(amina, chat, 3);
        mongo.getCollection("messages")
                .updateOne(
                        new Document("conversationId", new ObjectId(chat)).append("seq", 2L),
                        new Document("$set", new Document("bodyEnc", new Binary(new byte[5]))));

        var messages = only(sync(youssef, Map.of())).get("messages");

        assertThat(messages.get(0).get("unreadable").asBoolean()).isFalse();
        assertThat(messages.get(1).get("unreadable").asBoolean()).isTrue();
        assertThat(messages.get(1).get("body").isNull()).isTrue();
        assertThat(messages.get(2).get("body").asString()).isEqualTo(bodies.get(2));
    }

    @Test
    void aCallerWithNothingNewGetsAnEmptyAnswer() throws Exception {
        var loner = user("loner");

        var result = sync(loner, Map.of());

        assertThat(result.get("conversations")).isEmpty();
        assertThat(result.get("hasMore").asBoolean()).isFalse();
        // No body at all means no cursors.
        var empty = mvc.perform(post("/api/v1/sync")
                        .with(jwt().jwt(j -> j.subject(loner)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isOk());
        assertThat(json.readTree(empty.andReturn().getResponse().getContentAsString()))
                .isEqualTo(result);
    }

    @Test
    void requiresATokenAndAValidBody() throws Exception {
        mvc.perform(post("/api/v1/sync").contentType(MediaType.APPLICATION_JSON).content("{\"cursors\":{}}"))
                .andExpect(status().isUnauthorized());

        var me = user("v");
        for (var body : List.of(
                "{\"cursors\":{\"" + new ObjectId().toHexString() + "\":-1}}",
                "{\"cursors\":{\"" + new ObjectId().toHexString() + "\":null}}",
                "{\"cursors\":{\"" + "x".repeat(65) + "\":1}}",
                "{\"cursors\":{\"a\":\"many\"}}",
                tooManyCursors())) {
            mvc.perform(post("/api/v1/sync")
                            .with(jwt().jwt(j -> j.subject(me)))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
    }

    // ---- helpers ----

    private String user(String name) {
        if (run == null) {
            run = "os" + RUN.incrementAndGet() + "-";
        }
        KnownUsers.register(mongo, run + name); // story 3.0: signed in before joining a conversation
        return run + name;
    }

    /** Unique bodies, so a message out of order or delivered twice shows in the comparison. */
    private List<String> sendMany(String from, String conversationId, int count) {
        var bodies = new ArrayList<String>();
        for (int i = 0; i < count; i++) {
            var body = from + " #" + BODY.incrementAndGet();
            var result = sender.send(from, "phone", conversationId, "c-" + BODY.get(), new Content.Text(body));
            assertThat(result).isInstanceOf(MessageSender.Result.Ack.class);
            bodies.add(body);
        }
        return bodies;
    }

    private JsonNode sync(String userId, Map<String, Long> cursors) throws Exception {
        ResultActions result = mvc.perform(post("/api/v1/sync")
                        .with(jwt().jwt(j -> j.subject(userId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("cursors", cursors))))
                .andExpect(status().isOk());
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private static JsonNode only(JsonNode syncResult) {
        var conversations = syncResult.get("conversations");
        assertThat(conversations).hasSize(1);
        return conversations.get(0);
    }

    private static List<Long> seqs(JsonNode conversation) {
        var seqs = new ArrayList<Long>();
        conversation.get("messages").forEach(m -> seqs.add(m.get("seq").asLong()));
        return seqs;
    }

    private static Long cursor(JsonNode members, String userId, String field) {
        for (var m : members) {
            if (m.get("userId").asString().equals(userId)) {
                return m.get(field).isNull() ? null : m.get(field).asLong();
            }
        }
        throw new AssertionError(userId + " not in " + members);
    }

    private static String tooManyCursors() {
        var cursors = new StringBuilder("{\"cursors\":{");
        for (int i = 0; i <= 1_000; i++) {
            cursors.append(i == 0 ? "" : ",")
                    .append('"')
                    .append(new ObjectId().toHexString())
                    .append("\":0");
        }
        return cursors.append("}}").toString();
    }
}
