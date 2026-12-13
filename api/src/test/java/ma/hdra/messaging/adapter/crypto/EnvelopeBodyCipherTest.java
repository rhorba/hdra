package ma.hdra.messaging.adapter.crypto;

import static ma.hdra.messaging.adapter.crypto.AesGcmBodyCipherTest.randomKey;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.benmanes.caffeine.cache.Ticker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import javax.crypto.spec.SecretKeySpec;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Story 4.2 (database doc §3.4): each conversation's bodies are sealed under its own wrapped data key. */
class EnvelopeBodyCipherTest {

    static final String C1 = "65a1f0c2b3d4e5f601234567";
    static final String C2 = "65a1f0c2b3d4e5f601234568";

    final String masterKey = randomKey();
    final MasterKeys keys = new MasterKeys(masterKey, "");
    final KeyWrapper wrapper = new KeyWrapper(keys);
    final FakeKeyStore store = new FakeKeyStore();
    final List<Long> sleeps = new ArrayList<>();
    final AtomicLong nanos = new AtomicLong();
    final Ticker ticker = nanos::get;
    final EnvelopeBodyCipher cipher = cipher(store, keys);

    EnvelopeBodyCipher cipher(FakeKeyStore store, MasterKeys keys) {
        return new EnvelopeBodyCipher(store, new KeyWrapper(keys), keys, sleeps::add, ticker);
    }

    @Test
    void theFirstBodyOfAConversationCreatesItsVersion2KeyAndOpens() {
        var sealed = cipher.seal(C1, "salam, labas? 👋");

        assertThat(sealed.keyVersion()).isEqualTo(2);
        assertThat(new String(sealed.bodyEnc(), StandardCharsets.ISO_8859_1)).doesNotContain("salam");
        assertThat(store.all()).singleElement().satisfies(key -> {
            assertThat(key.conversationId()).isEqualTo(C1);
            assertThat(key.version()).isEqualTo(2);
            assertThat(key.kekId()).isEqualTo(keys.currentKekId());
        });
        assertThat(cipher.open(C1, sealed.bodyEnc(), 2)).isEqualTo("salam, labas? 👋");
    }

    @Test
    void laterBodiesReuseTheKeyAndEachConversationGetsItsOwn() {
        cipher.seal(C1, "one");
        var second = cipher.seal(C1, "two");
        cipher.seal(C2, "other");

        assertThat(second.keyVersion()).isEqualTo(2);
        assertThat(store.inserts).isEqualTo(2);
        assertThat(store.all()).extracting(WrappedDataKey::conversationId).containsExactly(C1, C2);
    }

    @Test
    void aSenderThatLosesTheRaceWaitsForTheWinnersKeyAndUsesIt() {
        var winnersDek = wrapper.newDataKey();
        store.loseNextInsert(stored(C1, 2, winnersDek), 3);

        var sealed = cipher.seal(C1, "after the race");

        assertThat(sealed.keyVersion()).isEqualTo(2);
        assertThat(sleeps).containsExactly(20L, 40L, 80L);
        assertThat(store.inserts).isOne();
        var body = AesGcm.open(
                new SecretKeySpec(winnersDek, "AES"), C1.getBytes(StandardCharsets.UTF_8), sealed.bodyEnc(), "Body");
        assertThat(new String(body, StandardCharsets.UTF_8)).isEqualTo("after the race");
    }

    @Test
    void aWinnersKeyThatNeverBecomesReadableFailsWithoutMakingAnotherVersion() {
        store.loseNextInsert(stored(C1, 2, wrapper.newDataKey()), Integer.MAX_VALUE);

        assertThatThrownBy(() -> cipher.seal(C1, "never sealed"))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(C1)
                .hasMessageNotContaining("never sealed");
        assertThat(sleeps).containsExactly(20L, 40L, 80L, 160L, 320L);
        assertThat(store.inserts).isOne();
    }

    @Test
    void version1BodiesSealedUnderTheMasterKeyStillOpen() {
        var legacy = new AesGcmBodyCipher(masterKey).seal(C1, "from before 4.2");

        assertThat(legacy.keyVersion()).isEqualTo(1);
        assertThat(cipher.open(C1, legacy.bodyEnc(), 1)).isEqualTo("from before 4.2");
        assertThat(store.finds).isZero();
    }

    @Test
    void version1BodiesSealedUnderThePreviousMasterKeyOpenDuringARotation() {
        var legacy = new AesGcmBodyCipher(masterKey).seal(C1, "old master key");
        var rotated = new MasterKeys(randomKey(), masterKey);

        assertThat(cipher(store, rotated).open(C1, legacy.bodyEnc(), 1)).isEqualTo("old master key");
    }

    @Test
    void aTamperedBodyDoesNotOpen() {
        var body = cipher.seal(C1, "pay 10").bodyEnc();
        body[body.length - 1] ^= 1;

        assertThatThrownBy(() -> cipher.open(C1, body, 2)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aBodyMovedToAnotherConversationDoesNotOpen() {
        var body = cipher.seal(C1, "for c1 only").bodyEnc();
        cipher.seal(C2, "c2 has its own key");

        assertThatThrownBy(() -> cipher.open(C2, body, 2)).isInstanceOf(IllegalStateException.class);
    }

    @ParameterizedTest
    @ValueSource(ints = {-1, 0, 3, 99})
    void anUnknownKeyVersionDoesNotOpen(int keyVersion) {
        var body = cipher.seal(C1, "x").bodyEnc();

        assertThatThrownBy(() -> cipher.open(C1, body, keyVersion))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(String.valueOf(keyVersion));
    }

    @Test
    void aBodyTooShortToBeSealedDoesNotOpen() {
        cipher.seal(C1, "x");

        for (var body : new byte[][] {null, new byte[0], new byte[27]}) {
            assertThatThrownBy(() -> cipher.open(C1, body, 2)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aKeyCopiedFromAnotherConversationDoesNotOpenAnything() {
        var body = cipher.seal(C1, "c1 secret").bodyEnc();
        var c1Key = store.all().getFirst();
        store.put(new WrappedDataKey(C2, 2, c1Key.wrapped(), c1Key.kekId(), c1Key.createdAt()));

        assertThatThrownBy(() -> cipher(store, keys).open(C2, body, 2)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void cachedKeysAndVersionsSpareTheStore() {
        var sealed = cipher.seal(C1, "one");
        var finds = store.finds;
        var latests = store.latests;

        cipher.seal(C1, "two");
        cipher.open(C1, sealed.bodyEnc(), 2);

        assertThat(store.finds).isEqualTo(finds);
        assertThat(store.latests).isEqualTo(latests);

        var otherNode = cipher(store, keys);
        otherNode.open(C1, sealed.bodyEnc(), 2);
        otherNode.open(C1, sealed.bodyEnc(), 2);
        assertThat(store.finds).isEqualTo(finds + 1);
    }

    @Test
    void aRotationOnAnotherNodeIsPickedUpOnceTheLatestVersionExpires() {
        cipher.seal(C1, "v2");
        new KeyRotation(store, wrapper, keys, cipher(store, keys)).rotate(C1);

        assertThat(cipher.seal(C1, "still v2 here").keyVersion()).isEqualTo(2);

        nanos.addAndGet(
                EnvelopeBodyCipher.LATEST_TTL.plus(Duration.ofSeconds(1)).toNanos());
        var after = cipher.seal(C1, "now v3");
        assertThat(after.keyVersion()).isEqualTo(3);
        assertThat(cipher.open(C1, after.bodyEnc(), 3)).isEqualTo("now v3");
    }

    @Test
    void errorsNameIdsAndVersionsButNoKeyMaterial() {
        var body = cipher.seal(C1, "the plaintext").bodyEnc();
        var wrapped = store.all().getFirst().wrapped();
        body[20] ^= 1;

        for (var call : List.<Runnable>of(() -> cipher.open(C1, body, 2), () -> cipher.open(C1, body, 7))) {
            assertThatThrownBy(call::run)
                    .isInstanceOf(IllegalStateException.class)
                    .satisfies(e -> assertThat(e.getMessage())
                            .doesNotContain("the plaintext")
                            .doesNotContain(masterKey)
                            .doesNotContain(new String(wrapped, StandardCharsets.ISO_8859_1))
                            .doesNotContain(new String(body, StandardCharsets.ISO_8859_1)));
        }
    }

    @Test
    void aStoreFailureMakesTheBodyUnreadableNamingIdsOnlyAndIsNotCached() {
        var sealed = cipher.seal(C1, "x");
        var otherNode = cipher(store, keys);
        store.findFailure = new RuntimeException("driver says: secret document content");

        assertThatThrownBy(() -> otherNode.open(C1, sealed.bodyEnc(), 2))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(C1)
                .hasMessageNotContaining("secret document content");

        store.findFailure = null;
        assertThat(otherNode.open(C1, sealed.bodyEnc(), 2)).isEqualTo("x");
    }

    @Test
    void concurrentMissesForTheSameKeyShareOneLookup() throws Exception {
        var sealed = cipher.seal(C1, "shared");
        var otherNode = cipher(store, keys);
        var finds = store.finds;
        store.onFind = () -> {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        var start = new java.util.concurrent.CountDownLatch(1);
        var results = new ArrayList<java.util.concurrent.Future<String>>();
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(8)) {
            for (var i = 0; i < 8; i++) {
                results.add(pool.submit(() -> {
                    start.await();
                    return otherNode.open(C1, sealed.bodyEnc(), 2);
                }));
            }
            start.countDown();
        }

        for (var result : results) {
            assertThat(result.get()).isEqualTo("shared");
        }
        assertThat(store.finds).isEqualTo(finds + 1);
    }

    private WrappedDataKey stored(String conversationId, int version, byte[] dek) {
        var wrapped = wrapper.wrap(conversationId, version, dek);
        return new WrappedDataKey(conversationId, version, wrapped.wrapped(), wrapped.kekId(), Instant.now());
    }
}
