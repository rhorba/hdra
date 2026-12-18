package ma.hdra.messaging;

import static ma.hdra.messaging.ConversationsApiIT.as;
import static ma.hdra.messaging.ConversationsApiIT.idOf;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.Date;
import java.util.List;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.application.ConversationRepository;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.ObjectId;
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
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Story 5.2: a group ADMIN turns the AI summary on or off with {@code PATCH /api/v1/conversations/{id}}; it is off
 * until then, also on conversations from before the setting existed. MembershipAuthzIT covers outsiders.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class ConversationSettingsIT {

    static final String URL = "/api/v1/conversations";
    static final MediaType PROBLEM = MediaType.APPLICATION_PROBLEM_JSON;

    @Autowired
    MockMvc mvc;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    ConversationRepository repository;

    String family;

    @BeforeEach
    void familyGroupWithAminaAsAdmin() throws Exception {
        mongo.getCollection("conversations").deleteMany(new Document());
        KnownUsers.register(mongo, "amina", "youssef", "salma");
        family = idOf(mvc.perform(post(URL)
                        .with(as("amina"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"GROUP\",\"title\":\"Family\",\"memberIds\":[\"youssef\",\"salma\"]}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.summaryEnabled").value(false)));
    }

    @Test
    void anAdminTurnsTheSummaryOnAndTheChangeIsStored(CapturedOutput output) throws Exception {
        setUpdatedAt(family, "2026-01-01T00:00:00Z");

        settings("amina", family, "{\"summaryEnabled\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(family))
                .andExpect(jsonPath("$.type").value("GROUP"))
                .andExpect(jsonPath("$.summaryEnabled").value(true))
                .andExpect(jsonPath("$.members.length()").value(3));

        var stored = stored(family);
        assertThat(stored.getBoolean("summaryEnabled")).isTrue();
        assertThat(stored.getDate("updatedAt")).isAfter(Date.from(Instant.parse("2026-01-01T00:00:00Z")));
        assertThat(stored.getList("members", Document.class)).hasSize(3);
        assertThat(output).contains("Summary setting saved: conversation=" + family + " summaryEnabled=true by=amina");
        mvc.perform(get(URL).with(as("youssef")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].summaryEnabled").value(true));
    }

    @Test
    void anAdminTurnsItOffAgainAndTheSameValueTwiceIsFine(CapturedOutput output) throws Exception {
        settings("amina", family, "{\"summaryEnabled\":true}").andExpect(status().isOk());
        var afterSave = stored(family);
        settings("amina", family, "{\"summaryEnabled\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summaryEnabled").value(true));
        // A no-op is not a save: no write, no updatedAt bump, and the audit line says so.
        assertThat(stored(family)).isEqualTo(afterSave);
        var saved = "Summary setting saved: conversation=" + family + " summaryEnabled=true by=amina";
        var unchanged = "Summary setting unchanged: conversation=" + family + " summaryEnabled=true by=amina";
        assertThat(output.getOut().split(java.util.regex.Pattern.quote(saved), -1))
                .hasSize(2);
        assertThat(output).contains(unchanged);

        settings("amina", family, "{\"summaryEnabled\":false}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summaryEnabled").value(false));
        settings("amina", family, "{\"summaryEnabled\":false}").andExpect(status().isOk());
        assertThat(stored(family).getBoolean("summaryEnabled")).isFalse();
    }

    @Test
    void aMemberWhoIsNotAnAdminIsForbiddenAndNothingChanges() throws Exception {
        var before = stored(family);

        settings("youssef", family, "{\"summaryEnabled\":true}")
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        assertThat(stored(family)).isEqualTo(before);
    }

    @Test
    void aDirectConversationIsAConflictAndNothingChanges() throws Exception {
        var direct = idOf(mvc.perform(post(URL)
                        .with(as("amina"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"DIRECT\",\"peerId\":\"youssef\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.summaryEnabled").value(false)));
        var before = stored(direct);

        settings("amina", direct, "{\"summaryEnabled\":true}")
                .andExpect(status().isConflict())
                .andExpect(content().contentTypeCompatibleWith(PROBLEM));
        assertThat(stored(direct)).isEqualTo(before);
    }

    @Test
    void aMissingOrNonBooleanValueIsABadRequest() throws Exception {
        var before = stored(family);

        // Strict: no coercion of strings or numbers, in either direction.
        for (var body : List.of(
                "{}",
                "{\"summaryEnabled\":null}",
                "{\"summaryEnabled\":\"maybe\"}",
                "{\"summaryEnabled\":[true]}",
                "{\"summaryEnabled\":\"true\"}",
                "{\"summaryEnabled\":\"false\"}",
                "{\"summaryEnabled\":1}",
                "{\"summaryEnabled\":0}")) {
            var response = settings("amina", family, body)
                    .andExpect(content().contentTypeCompatibleWith(PROBLEM))
                    .andReturn()
                    .getResponse();
            assertThat(response.getStatus()).as(body).isEqualTo(400);
        }
        assertThat(stored(family)).isEqualTo(before);
    }

    @Test
    void aConversationFromBeforeTheSettingReadsAsOff() throws Exception {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(family)),
                        new Document("$unset", new Document("summaryEnabled", "")));

        mvc.perform(get(URL).with(as("amina")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].summaryEnabled").value(false));
        settings("amina", family, "{\"summaryEnabled\":true}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summaryEnabled").value(true));
    }

    @Test
    void changingMembersKeepsTheSetting() throws Exception {
        settings("amina", family, "{\"summaryEnabled\":true}").andExpect(status().isOk());

        mvc.perform(patch(URL + "/" + family + "/members")
                        .with(as("amina"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"remove\":[\"salma\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summaryEnabled").value(true));
    }

    // --- the guarded write itself (MongoConversationRepository) ----------------------------------------------------

    @Test
    void theWriteRefusesAMemberEvenWhenAnotherMemberIsAdmin() {
        // $elemMatch: userId and role must match the same member; youssef is a MEMBER, amina the ADMIN.
        var before = stored(family);

        assertThat(repository.setSummaryEnabled(family, "youssef", true, Instant.now()))
                .isEmpty();
        assertThat(stored(family)).isEqualTo(before);
    }

    @Test
    void theWriteRefusesADirectConversation() throws Exception {
        var direct = idOf(mvc.perform(post(URL)
                        .with(as("amina"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"type\":\"DIRECT\",\"peerId\":\"youssef\"}"))
                .andExpect(status().isCreated()));
        var before = stored(direct);

        assertThat(repository.setSummaryEnabled(direct, "amina", true, Instant.now()))
                .isEmpty();
        assertThat(stored(direct)).isEqualTo(before);
    }

    @Test
    void theWriteLetsTheAdminSetTheFlag() {
        var now = Instant.parse("2026-06-01T12:00:00Z");

        var updated = repository.setSummaryEnabled(family, "amina", true, now);

        assertThat(updated).hasValueSatisfying(c -> {
            assertThat(c.summaryEnabled()).isTrue();
            assertThat(c.updatedAt()).isEqualTo(now);
            assertThat(c.members()).hasSize(3);
        });
        assertThat(stored(family).getBoolean("summaryEnabled")).isTrue();
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    private ResultActions settings(String me, String id, String json) throws Exception {
        return mvc.perform(patch(URL + "/" + id)
                .with(as(me))
                .contentType(MediaType.APPLICATION_JSON)
                .content(json));
    }

    private Document stored(String id) {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(id)))
                .first();
    }

    private void setUpdatedAt(String id, String instant) {
        mongo.getCollection("conversations")
                .updateOne(
                        new Document("_id", new ObjectId(id)),
                        new Document("$set", new Document("updatedAt", Date.from(Instant.parse(instant)))));
    }
}
