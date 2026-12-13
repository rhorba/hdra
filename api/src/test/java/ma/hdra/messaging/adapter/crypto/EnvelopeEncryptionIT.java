package ma.hdra.messaging.adapter.crypto;

import static ma.hdra.messaging.adapter.crypto.AesGcmBodyCipherTest.randomKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.BodyCipher;
import ma.hdra.messaging.application.BodyCipher.Sealed;
import ma.hdra.messaging.application.ConversationKeyStore;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.messaging.application.MessageHistoryService.Entry;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Story 4.2 (database doc §3.4): bodies are sealed under per-conversation data keys stored wrapped in
 * {@code conversationKeys}; version 1 bodies still read; data keys and master keys rotate without losing a body.
 */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class EnvelopeEncryptionIT {

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MessageHistoryService history;

    @Autowired
    BodyCipher cipher;

    @Autowired
    KeyRotation rotation;

    @Autowired
    MasterKeys masterKeys;

    @Autowired
    ConversationKeyStore store;

    @Autowired
    MongoTemplate mongo;

    @BeforeEach
    void knownUsers() {
        KnownUsers.register(mongo, "ee-a", "ee-b", "ee-c", "ee-d", "ee-e", "ee-f");
    }

    @Test
    void theFirstSendCreatesAVersion2KeyAndNoPlaintextReachesMongo() {
        var conversationId =
                conversations.startDirect("ee-a", "ee-b").conversation().id();

        send("ee-a", conversationId, "m-1", "a very private sentence");

        var doc = message(conversationId, 1);
        assertThat(doc.getInteger("keyVersion")).isEqualTo(2);
        assertThat(doc.toJson()).doesNotContain("a very private sentence");
        assertThat(new String(doc.get("bodyEnc", Binary.class).getData(), StandardCharsets.ISO_8859_1))
                .doesNotContain("a very private sentence");
        var key = store.find(conversationId, 2).orElseThrow();
        assertThat(key.kekId()).isEqualTo(masterKeys.currentKekId());
        assertThat(store.latest(conversationId).orElseThrow().version()).isEqualTo(2);
        assertThat(bodies("ee-b", conversationId)).containsExactly("a very private sentence");
    }

    @Test
    void aLegacyVersion1BodyIsStillReadThroughHistory() {
        var conversationId =
                conversations.startDirect("ee-a", "ee-c").conversation().id();
        send("ee-a", conversationId, "m-1", "placeholder");
        var legacy = new AesGcmBodyCipher(masterKeys.current()).seal(conversationId, "written before 4.2");
        mongo.getCollection("messages")
                .updateOne(
                        new Document("conversationId", new ObjectId(conversationId)).append("seq", 1L),
                        new Document(
                                "$set", new Document("bodyEnc", new Binary(legacy.bodyEnc())).append("keyVersion", 1)));

        assertThat(bodies("ee-c", conversationId)).containsExactly("written before 4.2");
    }

    @Test
    void afterARotationNewSendsUseVersion3AndVersion2BodiesStillRead() {
        var conversationId =
                conversations.startDirect("ee-a", "ee-d").conversation().id();
        send("ee-a", conversationId, "m-1", "under two");

        assertThat(rotation.rotate(conversationId)).isEqualTo(3);
        send("ee-d", conversationId, "m-2", "under three");

        assertThat(message(conversationId, 1).getInteger("keyVersion")).isEqualTo(2);
        assertThat(message(conversationId, 2).getInteger("keyVersion")).isEqualTo(3);
        assertThat(bodies("ee-a", conversationId)).containsExactly("under three", "under two");
    }

    @Test
    void aMasterKeyRotationRewrapsEveryDataKeyAndBodiesOpenWithoutTheOldKey() {
        var a = randomKey();
        var b = randomKey();
        var underA = new MasterKeys(a, "");
        var cipherA = new EnvelopeBodyCipher(store, new KeyWrapper(underA), underA);
        var rotationA = new KeyRotation(store, new KeyWrapper(underA), underA, cipherA);
        var ids = new ArrayList<String>();
        var sealed = new ArrayList<Sealed>();
        for (var i = 0; i < 5; i++) {
            var id = new ObjectId().toHexString();
            ids.add(id);
            sealed.add(cipherA.seal(id, "body " + i));
        }
        rotationA.rotate(ids.getFirst());
        ids.add(ids.getFirst());
        sealed.add(cipherA.seal(ids.getFirst(), "body 5"));

        var rotating = new MasterKeys(b, a);
        var result = new KeyRotation(
                        store,
                        new KeyWrapper(rotating),
                        rotating,
                        new EnvelopeBodyCipher(store, new KeyWrapper(rotating), rotating))
                .rewrapAll();

        assertThat(result).isEqualTo(new KeyRotation.RewrapResult(6, 0, 0));
        assertThat(store.wrappedBy(underA.currentKekId(), 100)).isEmpty();
        for (var i = 0; i < ids.size(); i++) {
            assertThat(store.find(ids.get(i), sealed.get(i).keyVersion())
                            .orElseThrow()
                            .kekId())
                    .isEqualTo(rotating.currentKekId());
        }
        var onlyB = new MasterKeys(b, "");
        var cipherB = new EnvelopeBodyCipher(store, new KeyWrapper(onlyB), onlyB);
        for (var i = 0; i < ids.size(); i++) {
            var body = sealed.get(i);
            assertThat(cipherB.open(ids.get(i), body.bodyEnc(), body.keyVersion()))
                    .isEqualTo("body " + i);
        }
    }

    @Test
    void aWrappedKeyCopiedOntoAnotherConversationDoesNotOpen() {
        var victim = new ObjectId().toHexString();
        var other = new ObjectId().toHexString();
        var body = cipher.seal(victim, "victim's words");
        var keys = mongo.getCollection("conversationKeys");
        var copy =
                keys.find(new Document("conversationId", new ObjectId(victim))).first();
        copy.remove("_id");
        copy.put("conversationId", new ObjectId(other));
        keys.insertOne(copy);

        var freshNode = new EnvelopeBodyCipher(store, new KeyWrapper(masterKeys), masterKeys);
        assertThatThrownBy(() -> freshNode.open(other, body.bodyEnc(), 2)).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> freshNode.seal(other, "into the copied key"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void concurrentFirstSendsEndWithExactlyOneVersion2KeyAndEveryBodyOpens() throws Exception {
        var conversationId = new ObjectId().toHexString();
        var threads = 8;
        var start = new CountDownLatch(1);
        List<Future<Sealed>> results = new ArrayList<>();
        try (var pool = Executors.newFixedThreadPool(threads)) {
            for (var i = 0; i < threads; i++) {
                var n = i;
                // A cipher per thread: as many nodes, none with a cached key.
                var node = new EnvelopeBodyCipher(store, new KeyWrapper(masterKeys), masterKeys);
                results.add(pool.submit(() -> {
                    start.await();
                    return node.seal(conversationId, "racer " + n);
                }));
            }
            start.countDown();
        }

        assertThat(mongo.getCollection("conversationKeys")
                        .countDocuments(new Document("conversationId", new ObjectId(conversationId))))
                .isOne();
        var reader = new EnvelopeBodyCipher(store, new KeyWrapper(masterKeys), masterKeys);
        for (var i = 0; i < threads; i++) {
            var sealed = results.get(i).get();
            assertThat(sealed.keyVersion()).isEqualTo(2);
            assertThat(reader.open(conversationId, sealed.bodyEnc(), 2)).isEqualTo("racer " + i);
        }
    }

    private void send(String userId, String conversationId, String clientMsgId, String body) {
        assertThat(sender.send(userId, "phone", conversationId, clientMsgId, new Content.Text(body)))
                .isInstanceOf(Result.Ack.class);
    }

    private Document message(String conversationId, long seq) {
        return mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)).append("seq", seq))
                .first();
    }

    private List<String> bodies(String me, String conversationId) {
        var page = history.page(me, conversationId, null, 50);
        assertThat(page.messages()).noneMatch(Entry::unreadable);
        return page.messages().stream().map(Entry::body).toList();
    }
}
