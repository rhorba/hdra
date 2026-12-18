package ma.hdra.ai;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.ai.application.AiSummaryPort;
import ma.hdra.media.application.MediaStore;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.ReadCursors;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.DeleteMessageService;
import ma.hdra.shared.flags.FeatureFlags;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Story 5.2: {@code POST /api/v1/conversations/{id}/summary} end to end with the offline echo provider (no model, no
 * network). Write limits are raised here so eleven summaries in a row reach the daily quota, not the rate limit.
 * MembershipAuthzIT covers outsiders, removed members, unknown and malformed ids.
 */
@SpringBootTest(
        properties = {
            // Exactly what AI_PROVIDER=echo sets.
            "hdra.ai.provider=echo",
            "spring.ai.model.chat=echo",
            "hdra.rate-limits.write.burst=100",
            "hdra.rate-limits.write.per-minute=600"
        })
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@ExtendWith(OutputCaptureExtension.class)
class SummaryApiIT {

    static final AtomicInteger RUN = new AtomicInteger();
    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ConversationService conversations;

    @Autowired
    MessageSender sender;

    @Autowired
    ReadCursors cursors;

    @Autowired
    DeleteMessageService deletes;

    @Autowired
    MediaStore store;

    @Autowired
    FeatureFlags flags;

    @MockitoSpyBean
    AiSummaryPort port;

    String amina;
    String youssef;
    String salma;
    String family;
    int sent;

    @BeforeEach
    void aFamilyGroupWithSummariesOnAndTheFlagOnForItsMembers() {
        reset(port);
        var run = "sum" + RUN.incrementAndGet() + "-";
        amina = run + "amina";
        youssef = run + "youssef";
        salma = run + "salma";
        KnownUsers.register(mongo, amina, youssef, salma, run + "newcomer");
        family = conversations
                .createGroup(amina, "Family", List.of(youssef, salma))
                .id();
        conversations.setSummaryEnabled(amina, family, true);
        flagFor(amina, youssef, salma, run + "newcomer");
    }

    @Test
    void summarisesWhatTheCallerHasNotReadAndStoresNothing(CapturedOutput output) throws Exception {
        send(amina, "secret dinner plan");
        send(youssef, "at eight?");
        send(amina, "yes");
        send(youssef, "ok");
        cursors.advance(family, salma, 1, ReadCursors.Kind.READ);
        long messagesBefore = messageCount();

        summary(salma)
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(
                        jsonPath("$.summary").value("Echo summary of 3 messages from " + youssef + ", " + amina + "."))
                .andExpect(jsonPath("$.messageCount").value(3))
                .andExpect(jsonPath("$.fromSeq").value(2))
                .andExpect(jsonPath("$.toSeq").value(4));

        assertThat(quota(salma)).isEqualTo("1");
        assertThat(messageCount()).as("nothing stored").isEqualTo(messagesBefore);
        assertThat(output.getAll()).doesNotContain("secret dinner plan").doesNotContain("at eight?");
    }

    @Test
    void aMemberWhoJoinedLateGetsOnlyWhatWasSentAfterTheyJoined() throws Exception {
        send(amina, "before you came");
        send(youssef, "also before");
        var newcomer = amina.replace("amina", "newcomer");
        conversations.changeMembers(amina, family, List.of(newcomer), List.of());
        long joinedAt = lastSeq();
        send(amina, "welcome");

        summary(newcomer)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").value("Echo summary of 1 message from " + amina + "."))
                .andExpect(jsonPath("$.messageCount").value(1))
                .andExpect(jsonPath("$.fromSeq").value(joinedAt + 1))
                .andExpect(jsonPath("$.toSeq").value(joinedAt + 1));
    }

    @Test
    void anAfterSeqBelowTheReadCursorSummarisesWhatWasJustMarkedRead() throws Exception {
        send(amina, "one");
        send(youssef, "two");
        send(amina, "three");
        cursors.advance(family, salma, 3, ReadCursors.Kind.READ); // the client marked it read on open

        summary(salma, family, "1")
                .andExpect(status().isOk())
                .andExpect(
                        jsonPath("$.summary").value("Echo summary of 2 messages from " + youssef + ", " + amina + "."))
                .andExpect(jsonPath("$.messageCount").value(2))
                .andExpect(jsonPath("$.fromSeq").value(2))
                .andExpect(jsonPath("$.toSeq").value(3));
    }

    @Test
    void anAfterSeqBelowTheJoinPointIsClampedToIt() throws Exception {
        send(amina, "before you came");
        send(youssef, "also before");
        var newcomer = amina.replace("amina", "newcomer");
        conversations.changeMembers(amina, family, List.of(newcomer), List.of());
        long joinedAt = lastSeq();
        send(amina, "welcome");

        summary(newcomer, family, "0")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").value("Echo summary of 1 message from " + amina + "."))
                .andExpect(jsonPath("$.fromSeq").value(joinedAt + 1))
                .andExpect(jsonPath("$.toSeq").value(joinedAt + 1));
    }

    @Test
    void aNegativeOrNonNumericAfterSeqIs400() throws Exception {
        send(amina, "hi");

        summary(salma, family, "-1").andExpect(status().isBadRequest());
        summary(salma, family, "abc").andExpect(status().isBadRequest());
        verify(port, never()).summarise(any());
        assertThat(quota(salma)).isNull();
    }

    @Test
    void imagesDeletedMessagesAndDeleteEventsAreLeftOut() throws Exception {
        send(amina, "look");
        var mediaId = UUID.randomUUID().toString();
        store.put("media/" + family + "/" + mediaId, new byte[] {1, 2, 3}, "image/png");
        assertThat(sender.send(youssef, "phone", family, "img-1", new Content.Image(mediaId, 10, 10)))
                .isInstanceOf(Result.Ack.class);
        send(youssef, "oops");
        deletes.deleteForEveryone(youssef, family, 3);
        assertThat(lastSeq()).isEqualTo(4);

        summary(salma)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary").value("Echo summary of 1 message from " + amina + "."))
                .andExpect(jsonPath("$.messageCount").value(1))
                .andExpect(jsonPath("$.fromSeq").value(1))
                .andExpect(jsonPath("$.toSeq").value(1));
    }

    @Test
    void nothingUnreadAnswersAnEmptySummaryWithoutTheModelOrTheQuota() throws Exception {
        send(amina, "hi");
        cursors.advance(family, salma, 1, ReadCursors.Kind.READ);

        summary(salma)
                .andExpect(status().isOk())
                .andExpect(
                        content().json("{\"summary\":null,\"messageCount\":0,\"fromSeq\":null,\"toSeq\":null}", true));

        verify(port, never()).summarise(any());
        assertThat(quota(salma)).isNull();
    }

    @Test
    void withTheFlagOffItIs403AndNothingIsRead() throws Exception {
        send(amina, "hi");
        flagFor(amina, youssef);

        summary(salma)
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("Summaries are not available to you yet."));
        verify(port, never()).summarise(any());
        assertThat(quota(salma)).isNull();
    }

    @Test
    void aGroupThatHasNotOptedInIs409() throws Exception {
        send(amina, "hi");
        conversations.setSummaryEnabled(amina, family, false);

        summary(salma)
                .andExpect(status().isConflict())
                .andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("Summaries are off for this group."));
        verify(port, never()).summarise(any());
    }

    @Test
    void aDirectConversationIs409() throws Exception {
        var direct = conversations.startDirect(amina, youssef).conversation().id();
        assertThat(sender.send(amina, "phone", direct, "d-1", new Content.Text("hi")))
                .isInstanceOf(Result.Ack.class);

        summary(youssef, direct)
                .andExpect(status().isConflict())
                .andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("A direct conversation has no summary."));
    }

    @Test
    void theElevenSummaryOfTheDayIs429UntilUtcMidnight() throws Exception {
        send(amina, "hi");
        for (int i = 0; i < 10; i++) {
            summary(salma).andExpect(status().isOk());
        }
        clearInvocations(port);

        var refused = summary(salma)
                .andExpect(status().isTooManyRequests())
                .andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("Daily summary limit reached, try again tomorrow."))
                .andExpect(header().exists("Retry-After"))
                .andReturn()
                .getResponse();

        assertThat(Long.parseLong(refused.getHeader("Retry-After"))).isBetween(1L, 86_400L);
        verify(port, never()).summarise(any());
        assertThat(quota(salma)).as("a refused call counts nothing").isEqualTo("10");
        assertThat(redis.getExpire(quotaKey(salma))).isBetween(86_400L, 48 * 3_600L);
        summary(youssef).andExpect(status().isOk());
    }

    @Test
    void aProviderFailureIs503AndTheSummaryIsRefunded() throws Exception {
        send(amina, "hi");
        doThrow(new IllegalStateException("provider down")).when(port).summarise(any());

        summary(salma)
                .andExpect(status().isServiceUnavailable())
                .andExpect(content().contentType(PROBLEM))
                .andExpect(jsonPath("$.detail").value("Summary unavailable, try again later."))
                .andExpect(header().string("Retry-After", "30"));
        assertThat(quota(salma)).isEqualTo("0");

        reset(port);
        summary(salma).andExpect(status().isOk());
        verify(port, times(1)).summarise(any());
        assertThat(quota(salma)).isEqualTo("1");
    }

    @Test
    void anOutsiderGetsTheSameNotFoundAsTheHistoryRoute() throws Exception {
        var outsider = amina.replace("amina", "newcomer");

        var summary =
                summary(outsider).andExpect(status().isNotFound()).andReturn().getResponse();
        var history = mvc.perform(
                        get("/api/v1/conversations/{id}/messages", family).with(jwt().jwt(j -> j.subject(outsider))))
                .andExpect(status().isNotFound())
                .andReturn()
                .getResponse();

        assertThat(summary.getContentType()).isEqualTo(history.getContentType());
        assertThat(withoutInstance(summary.getContentAsString()))
                .isEqualTo(withoutInstance(history.getContentAsString()));
        assertThat(quota(outsider)).isNull();
    }

    // --- helpers ----------------------------------------------------------------------------------------------------

    private ResultActions summary(String userId) throws Exception {
        return summary(userId, family);
    }

    private ResultActions summary(String userId, String conversationId) throws Exception {
        return mvc.perform(
                post("/api/v1/conversations/{id}/summary", conversationId).with(jwt().jwt(j -> j.subject(userId))));
    }

    private ResultActions summary(String userId, String conversationId, String afterSeq) throws Exception {
        return mvc.perform(post("/api/v1/conversations/{id}/summary", conversationId)
                .param("afterSeq", afterSeq)
                .with(jwt().jwt(j -> j.subject(userId))));
    }

    private void send(String senderId, String body) {
        assertThat(sender.send(senderId, "phone", family, "m-" + (++sent), new Content.Text(body)))
                .isInstanceOf(Result.Ack.class);
    }

    /** The {@code ai-summary} flag on for exactly these users (allow-listed, 0 %), effective at once on this node. */
    private void flagFor(String... userIds) {
        mongo.getCollection("featureFlags")
                .replaceOne(
                        new Document("_id", "ai-summary"),
                        new Document("_id", "ai-summary")
                                .append("enabled", true)
                                .append("percent", 0)
                                .append("allowUsers", List.of(userIds))
                                .append("updatedAt", new Date()),
                        new com.mongodb.client.model.ReplaceOptions().upsert(true));
        flags.invalidate();
    }

    private String quota(String userId) {
        return redis.opsForValue().get(quotaKey(userId));
    }

    private static String quotaKey(String userId) {
        return "hdra:ai:quota:" + userId + ":" + LocalDate.now(ZoneOffset.UTC);
    }

    private long lastSeq() {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new org.bson.types.ObjectId(family)))
                .first()
                .get("lastSeq", Number.class)
                .longValue();
    }

    private long messageCount() {
        return mongo.getCollection("messages").countDocuments();
    }

    private static String withoutInstance(String body) {
        return body.replaceAll("\"instance\":\"[^\"]*\",?", "");
    }
}
