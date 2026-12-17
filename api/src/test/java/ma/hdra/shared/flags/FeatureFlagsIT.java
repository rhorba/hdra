package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;

/** Story 5.1: M011's validator refuses malformed flags, and {@link FeatureFlags} reads what Mongo holds. */
@Testcontainers
class FeatureFlagsIT {

    static final String VALIDATION_FAILED = "Document failed validation";

    @Container
    static final MongoDBContainer MONGO = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));

    static MongoClient client;
    MongoTemplate mongo;

    @BeforeAll
    static void connect() {
        client = MongoClients.create(MONGO.getReplicaSetUrl());
    }

    @AfterAll
    static void disconnect() {
        client.close();
    }

    @BeforeEach
    void migratedDatabase() {
        mongo = new MongoTemplate(client, "flags-it");
        mongo.getDb().drop();
        var migration = new M011FeatureFlagsCollection();
        assertThat(migration.id()).isEqualTo("011-feature-flags-collection");
        migration.apply(mongo);
    }

    static Document flag(String name, Object percent) {
        return new Document("_id", name)
                .append("enabled", true)
                .append("percent", percent)
                .append("allowUsers", List.of("amina"))
                .append("updatedAt", new Date());
    }

    @Test
    void acceptsAWellFormedFlag() {
        assertThatCode(() -> insert(flag("ai-summary", 30))).doesNotThrowAnyException();
    }

    @Test
    void rejectsAPercentAboveHundred() {
        assertThatThrownBy(() -> insert(flag("ai-summary", 150))).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsANegativePercent() {
        assertThatThrownBy(() -> insert(flag("ai-summary", -1))).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsANameOutsideThePattern() {
        assertThatThrownBy(() -> insert(flag("AI Summary", 10))).hasMessageContaining(VALIDATION_FAILED);
        assertThatThrownBy(() -> insert(flag("-ai", 10))).hasMessageContaining(VALIDATION_FAILED);
        assertThatThrownBy(() -> insert(flag("a".repeat(65), 10))).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void rejectsAFlagMissingAField() {
        var doc = flag("ai-summary", 10);
        doc.remove("enabled");

        assertThatThrownBy(() -> insert(doc)).hasMessageContaining(VALIDATION_FAILED);
    }

    @Test
    void migrationIsIdempotent() {
        assertThatCode(() -> new M011FeatureFlagsCollection().apply(mongo)).doesNotThrowAnyException();
    }

    @Test
    void isOnReadsAFlagSavedToMongo() {
        insert(flag("ai-summary", 0));
        insert(flag("everyone", 100).append("allowUsers", List.of()));
        var flags = new FeatureFlags(
                new MongoFlagStore(mongo), Clock.systemUTC(), Duration.ofSeconds(30), new SimpleMeterRegistry());

        assertThat(flags.isOn("ai-summary", "amina")).as("allow-listed").isTrue();
        assertThat(flags.isOn("ai-summary", "youssef")).isFalse();
        assertThat(flags.isOn("everyone", "youssef")).isTrue();
        assertThat(flags.enabledFor("amina")).containsExactly("ai-summary", "everyone");
    }

    @Test
    void storeMapsEveryField() {
        var at = Instant.parse("2026-12-17T10:00:00Z");
        insert(flag("ai-summary", 30).append("updatedAt", Date.from(at)));

        assertThat(new MongoFlagStore(mongo).findAll())
                .containsExactly(new FeatureFlag("ai-summary", true, 30, java.util.Set.of("amina"), at));
    }

    private void insert(Document doc) {
        mongo.getCollection(M011FeatureFlagsCollection.COLLECTION).insertOne(doc);
    }
}
