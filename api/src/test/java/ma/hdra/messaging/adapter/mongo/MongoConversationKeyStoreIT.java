package ma.hdra.messaging.adapter.mongo;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.application.ConversationKeyStore;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Story 4.2: wrapped data keys are stored once per {conversation, version} and re-wrapped only conditionally. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class MongoConversationKeyStoreIT {

    // Conversation ids are ObjectIds in hex, as everywhere else in messaging.
    static final String C1 = new ObjectId().toHexString();
    static final String C2 = new ObjectId().toHexString();
    static final String C3 = new ObjectId().toHexString();
    static final String C4 = new ObjectId().toHexString();

    @Autowired
    MongoTemplate mongo;

    @Autowired
    ConversationKeyStore store;

    @BeforeEach
    void emptyKeys() {
        // deleteMany, not drop: the validator and indexes from M009 stay.
        mongo.getCollection("conversationKeys").deleteMany(new Document());
    }

    @Test
    void findsAStoredKey() {
        var key = key(C1, 2, "kek-a");

        assertThat(store.insert(key)).isTrue();

        assertThat(store.find(C1, 2)).contains(key);
        assertThat(store.find(C1, 3)).isEmpty();
        assertThat(store.find(C2, 2)).isEmpty();
    }

    @Test
    void refusesASecondKeyWithTheSameVersionWithoutThrowing() {
        store.insert(key(C1, 2, "kek-a"));

        assertThat(store.insert(key(C1, 2, "kek-b"))).isFalse();
        assertThat(store.find(C1, 2).orElseThrow().kekId()).isEqualTo("kek-a");
    }

    @Test
    void allowsTheSameVersionInAnotherConversation() {
        store.insert(key(C1, 2, "kek-a"));

        assertThat(store.insert(key(C2, 2, "kek-a"))).isTrue();
    }

    @Test
    void latestIsTheHighestVersion() {
        store.insert(key(C1, 3, "kek-a"));
        store.insert(key(C1, 2, "kek-a"));
        store.insert(key(C2, 4, "kek-a"));

        assertThat(store.latest(C1).orElseThrow().version()).isEqualTo(3);
        assertThat(store.latest(C3)).isEmpty();
    }

    @Test
    void listsTheKeysWrappedByAMasterKeyUpToTheLimit() {
        store.insert(key(C1, 2, "kek-a"));
        store.insert(key(C2, 2, "kek-a"));
        store.insert(key(C3, 2, "kek-a"));
        store.insert(key(C4, 2, "kek-b"));

        assertThat(store.wrappedBy("kek-a", 10))
                .extracting(WrappedDataKey::conversationId)
                .containsExactlyInAnyOrder(C1, C2, C3);
        assertThat(store.wrappedBy("kek-a", 2)).hasSize(2);
        assertThat(store.wrappedBy("kek-z", 10)).isEmpty();
    }

    @Test
    void rewrapsOnlyWhileStillWrappedByTheExpectedMasterKey() {
        store.insert(key(C1, 2, "kek-a"));

        assertThat(store.rewrap(C1, 2, "kek-b", new byte[] {9, 9}, "kek-c")).isFalse();
        assertThat(store.find(C1, 2).orElseThrow().kekId()).isEqualTo("kek-a");

        assertThat(store.rewrap(C1, 2, "kek-a", new byte[] {7, 7, 7}, "kek-b")).isTrue();
        var rewrapped = store.find(C1, 2).orElseThrow();
        assertThat(rewrapped.kekId()).isEqualTo("kek-b");
        assertThat(rewrapped.wrapped()).containsExactly(7, 7, 7);

        assertThat(store.rewrap(C1, 2, "kek-a", new byte[] {8}, "kek-c")).isFalse();
        assertThat(store.rewrap(C1, 3, "kek-b", new byte[] {8}, "kek-c")).isFalse();
        assertThat(store.wrappedBy("kek-a", 10)).isEmpty();
    }

    @Test
    void storesTheConversationIdAsAnObjectId() {
        store.insert(key(C1, 2, "kek-a"));

        var doc = mongo.getCollection("conversationKeys").find().first();
        assertThat(doc.get("conversationId")).isEqualTo(new ObjectId(C1));
    }

    @Test
    void neverPrintsTheWrappedBytes() {
        // A fixed id: a random ObjectId's hex can itself contain "42" and fail the check below for the wrong reason.
        var id = "aaaaaaaaaaaaaaaaaaaaaaaa";
        var key = new WrappedDataKey(id, 2, new byte[] {42, 43, 44}, "kek-a", Instant.EPOCH);

        assertThat(key.toString()).contains("3 bytes").doesNotContain("42");
        assertThat(key).isEqualTo(new WrappedDataKey(id, 2, new byte[] {42, 43, 44}, "kek-a", Instant.EPOCH));
        assertThat(key.hashCode())
                .isEqualTo(new WrappedDataKey(id, 2, new byte[] {42, 43, 44}, "kek-a", Instant.EPOCH).hashCode());
        assertThat(key).isNotEqualTo(new WrappedDataKey(id, 2, new byte[] {42, 43, 45}, "kek-a", Instant.EPOCH));
    }

    private static WrappedDataKey key(String conversationId, int version, String kekId) {
        // Mongo stores milliseconds, so a truncated instant reads back equal.
        return new WrappedDataKey(
                conversationId,
                version,
                new byte[] {1, 2, 3, (byte) version},
                kekId,
                Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }
}
