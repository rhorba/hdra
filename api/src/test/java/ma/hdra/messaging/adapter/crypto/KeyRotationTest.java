package ma.hdra.messaging.adapter.crypto;

import static ma.hdra.messaging.adapter.crypto.AesGcmBodyCipherTest.randomKey;
import static ma.hdra.messaging.adapter.crypto.EnvelopeBodyCipherTest.C1;
import static ma.hdra.messaging.adapter.crypto.EnvelopeBodyCipherTest.C2;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.benmanes.caffeine.cache.Ticker;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import ma.hdra.messaging.application.BodyCipher.Sealed;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/** Story 4.2: data key rotation per conversation, and re-wrapping data keys after a master key rotation. */
class KeyRotationTest {

    final FakeKeyStore store = new FakeKeyStore();

    record Node(MasterKeys keys, KeyWrapper wrapper, EnvelopeBodyCipher cipher, KeyRotation rotation) {}

    Node node(MasterKeys keys) {
        var wrapper = new KeyWrapper(keys);
        var cipher = new EnvelopeBodyCipher(store, wrapper, keys, millis -> {}, Ticker.systemTicker());
        return new Node(keys, wrapper, cipher, new KeyRotation(store, wrapper, keys, cipher));
    }

    final Node node = node(new MasterKeys(randomKey(), ""));

    @Test
    void rotatingCreatesTheNextVersionAndNewBodiesUseItAtOnce() {
        var before = node.cipher().seal(C1, "under v2");

        assertThat(node.rotation().rotate(C1)).isEqualTo(3);

        var after = node.cipher().seal(C1, "under v3");
        assertThat(after.keyVersion()).isEqualTo(3);
        assertThat(store.all()).extracting(WrappedDataKey::version).containsExactly(2, 3);
        assertThat(node.cipher().open(C1, before.bodyEnc(), 2)).isEqualTo("under v2");
        assertThat(node.cipher().open(C1, after.bodyEnc(), 3)).isEqualTo("under v3");
    }

    @Test
    void rotatingAConversationWithoutAKeyCreatesVersion2() {
        assertThat(node.rotation().rotate(C1)).isEqualTo(2);
        assertThat(node.cipher().seal(C1, "x").keyVersion()).isEqualTo(2);
    }

    @Test
    void aConcurrentRotationToTheSameVersionWinsAndItsKeyIsUsed() {
        node.cipher().seal(C1, "v2");
        var winnersDek = node.wrapper().newDataKey();
        var wrapped = node.wrapper().wrap(C1, 3, winnersDek);
        store.loseNextInsert(new WrappedDataKey(C1, 3, wrapped.wrapped(), wrapped.kekId(), Instant.now()), 2);

        assertThat(node.rotation().rotate(C1)).isEqualTo(3);

        var sealed = node.cipher().seal(C1, "v3");
        assertThat(sealed.keyVersion()).isEqualTo(3);
        assertThat(store.all()).extracting(WrappedDataKey::version).containsExactly(2, 3);
        assertThat(node(node.keys()).cipher().open(C1, sealed.bodyEnc(), 3)).isEqualTo("v3");
    }

    @Test
    void rewrapMovesEveryKeyToTheNewMasterKeyAndBodiesOpenWithoutTheOldOne() {
        var a = randomKey();
        var b = randomKey();
        var underA = node(new MasterKeys(a, ""));
        var bodies = new ArrayList<Sealed>();
        var conversations = new ArrayList<String>();
        // More than a page, so the rewrap has to come back for the rest.
        for (var i = 0; i < KeyRotation.PAGE + 30; i++) {
            var conversation = new ObjectId().toHexString();
            conversations.add(conversation);
            bodies.add(underA.cipher().seal(conversation, "body " + i));
        }
        underA.rotation().rotate(conversations.getFirst());
        conversations.add(conversations.getFirst());
        bodies.add(underA.cipher().seal(conversations.getFirst(), "after rotation"));

        var rotating = node(new MasterKeys(b, a));
        var result = rotating.rotation().rewrapAll();

        assertThat(result).isEqualTo(new KeyRotation.RewrapResult(KeyRotation.PAGE + 31, 0, 0));
        assertThat(store.all())
                .extracting(WrappedDataKey::kekId)
                .containsOnly(rotating.keys().currentKekId());
        var onlyB = node(new MasterKeys(b, ""));
        for (var i = 0; i < bodies.size(); i++) {
            var sealed = bodies.get(i);
            assertThat(onlyB.cipher().open(conversations.get(i), sealed.bodyEnc(), sealed.keyVersion()))
                    .startsWith(i == bodies.size() - 1 ? "after rotation" : "body ");
        }
    }

    @Test
    void aCorruptKeyIsCountedAsFailedLeftAloneAndDoesNotStopTheRest() {
        var a = randomKey();
        var underA = node(new MasterKeys(a, ""));
        var aKekId = underA.keys().currentKekId();
        // Corrupt keys first, so they would fill the first page if they were not skipped.
        for (var i = 0; i < KeyRotation.PAGE + 1; i++) {
            store.put(new WrappedDataKey(new ObjectId().toHexString(), 2, new byte[60], aKekId, Instant.now()));
        }
        underA.cipher().seal(C1, "fine");
        underA.cipher().seal(C2, "fine too");

        var result = node(new MasterKeys(randomKey(), a)).rotation().rewrapAll();

        assertThat(result).isEqualTo(new KeyRotation.RewrapResult(2, KeyRotation.PAGE + 1, KeyRotation.PAGE + 1));
        assertThat(store.wrappedBy(aKekId, 1000)).hasSize(KeyRotation.PAGE + 1);
    }

    @Test
    void withoutAPreviousMasterKeyRewrapDoesNothing() {
        node.cipher().seal(C1, "x");

        assertThat(node.rotation().rewrapAll()).isEqualTo(new KeyRotation.RewrapResult(0, 0, 0));
        assertThat(store.wrappedByCalls).isZero();
        node.rotation().startRewraps();
        node.rotation().destroy();
        assertThat(store.wrappedByCalls).isZero();
    }

    @Test
    void theStartupRewrapRunsInTheBackgroundAndMovesTheKeys() throws Exception {
        var a = randomKey();
        node(new MasterKeys(a, "")).cipher().seal(C1, "x");
        var rotating = node(new MasterKeys(randomKey(), a));

        rotating.rotation().startRewraps();

        var deadline = System.nanoTime() + 5_000_000_000L;
        List<WrappedDataKey> keys;
        do {
            Thread.sleep(10);
            keys = store.all();
        } while (!keys.getFirst().kekId().equals(rotating.keys().currentKekId()) && System.nanoTime() < deadline);
        rotating.rotation().destroy();
        assertThat(keys.getFirst().kekId()).isEqualTo(rotating.keys().currentKekId());
    }

    @Test
    void aKeyTheStoreRefusesToRewrapIsCountedAsFailedAndTheRestMove() {
        var a = randomKey();
        var underA = node(new MasterKeys(a, ""));
        underA.cipher().seal(C1, "refused");
        underA.cipher().seal(C2, "fine");
        store.rewrapFailures.add(C1);

        var result = node(new MasterKeys(randomKey(), a)).rotation().rewrapAll();

        assertThat(result).isEqualTo(new KeyRotation.RewrapResult(1, 1, 1));
    }

    @Test
    void aLaterRunMovesKeysWrappedUnderTheOldMasterKeyByNodesNotYetRestarted() {
        var a = randomKey();
        var oldNode = node(new MasterKeys(a, ""));
        var newNode = node(new MasterKeys(randomKey(), a));
        oldNode.cipher().seal(C1, "before");
        assertThat(newNode.rotation().rewrapAll()).isEqualTo(new KeyRotation.RewrapResult(1, 0, 0));

        oldNode.cipher().seal(C2, "during the rolling deploy");

        assertThat(newNode.rotation().rewrapAll()).isEqualTo(new KeyRotation.RewrapResult(1, 0, 0));
        assertThat(store.all())
                .extracting(WrappedDataKey::kekId)
                .containsOnly(newNode.keys().currentKekId());
    }

    @Test
    void aRotatedVersionCannotBeReplacedByAnOlderOneOnThisNode() {
        node.cipher().seal(C1, "v2");
        node.rotation().rotate(C1);

        // A seal that looked up version 2 before the rotation finishes after it.
        node.cipher().useLatest(C1, 2);

        assertThat(node.cipher().seal(C1, "v3").keyVersion()).isEqualTo(3);
    }
}
