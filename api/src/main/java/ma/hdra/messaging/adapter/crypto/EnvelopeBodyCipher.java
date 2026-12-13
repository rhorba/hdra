package ma.hdra.messaging.adapter.crypto;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Ticker;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.Supplier;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import ma.hdra.messaging.application.BodyCipher;
import ma.hdra.messaging.application.ConversationKeyStore;
import ma.hdra.messaging.application.ConversationKeyStore.WrappedDataKey;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Story 4.2 (database doc §3.4): envelope encryption. Every body is sealed under its conversation's latest data key
 * (version 2 and up, created on the first send) with AES-256-GCM and the conversation id as AAD; data keys are stored
 * only wrapped under the master key. Version 1 bodies, sealed directly under the master key before this story, still
 * open. Unwrapped data keys are cached per node; so is each conversation's latest version, briefly, so a rotation on
 * another node is picked up within {@link #LATEST_TTL}. A body sealed under a slightly stale version still opens.
 */
@Component
class EnvelopeBodyCipher implements BodyCipher {

    static final int FIRST_VERSION = 2;
    static final Duration LATEST_TTL = Duration.ofSeconds(30);

    /**
     * Between a lost insert race and the winner's key becoming majority-committed. The duplicate check can see the
     * winner's write before a majority read can, so the loser waits rather than reading weaker or making another key.
     */
    private static final long[] BACKOFF_MS = {20, 40, 80, 160, 320};

    /** Test seam for the backoff. */
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private record DekId(String conversationId, int version) {}

    private final ConversationKeyStore store;
    private final KeyWrapper wrapper;
    private final List<AesGcmBodyCipher> legacy;
    private final Sleeper sleeper;
    private final Cache<DekId, SecretKey> deks;
    private final Cache<String, Integer> latest;

    @Autowired
    EnvelopeBodyCipher(ConversationKeyStore store, KeyWrapper wrapper, MasterKeys keys) {
        this(store, wrapper, keys, Thread::sleep, Ticker.systemTicker());
    }

    EnvelopeBodyCipher(
            ConversationKeyStore store, KeyWrapper wrapper, MasterKeys keys, Sleeper sleeper, Ticker ticker) {
        this.store = store;
        this.wrapper = wrapper;
        this.sleeper = sleeper;
        // Version 1 bodies were sealed under whichever master key was current then: during a master key rotation
        // that is the previous one.
        var legacyCiphers = new ArrayList<AesGcmBodyCipher>(2);
        legacyCiphers.add(new AesGcmBodyCipher(keys.current()));
        keys.previousKekId()
                .flatMap(keys::byKekId)
                .ifPresent(previous -> legacyCiphers.add(new AesGcmBodyCipher(previous)));
        this.legacy = List.copyOf(legacyCiphers);
        this.deks = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterAccess(Duration.ofHours(1))
                .ticker(ticker)
                .build();
        this.latest = Caffeine.newBuilder()
                .maximumSize(10_000)
                .expireAfterWrite(LATEST_TTL)
                .ticker(ticker)
                .build();
    }

    @Override
    public Sealed seal(String conversationId, String plaintext) {
        var version = latest.getIfPresent(conversationId);
        SecretKey dek;
        if (version != null) {
            dek = dek(conversationId, version);
        } else {
            var found = store.latest(conversationId);
            if (found.isPresent()) {
                version = found.get().version();
                dek = cached(conversationId, version, () -> found.get());
            } else {
                version = FIRST_VERSION;
                dek = create(conversationId, FIRST_VERSION).key();
            }
            useLatest(conversationId, version);
        }
        var body = AesGcm.seal(
                dek, AesGcmBodyCipher.aad(conversationId), plaintext.getBytes(StandardCharsets.UTF_8), "Body");
        return new Sealed(body, version);
    }

    @Override
    public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
        if (keyVersion == AesGcmBodyCipher.KEY_VERSION) {
            return openLegacy(conversationId, bodyEnc);
        }
        if (keyVersion < FIRST_VERSION) {
            throw new IllegalStateException("Unknown key version " + keyVersion);
        }
        var dek = dek(conversationId, keyVersion);
        return new String(
                AesGcm.open(dek, AesGcmBodyCipher.aad(conversationId), bodyEnc, "Body"), StandardCharsets.UTF_8);
    }

    /** A data key, and whether this call stored it ({@code false}: another sender or rotation stored it first). */
    record DataKey(SecretKey key, boolean created) {}

    /**
     * Stores a fresh data key as {@code version}. If another sender or rotation stored that version first, waits for
     * theirs to be majority-committed and uses it instead.
     *
     * @return the data key stored as {@code version}, whoever made it
     * @throws IllegalStateException when the winner's key is still not readable after the backoff
     */
    DataKey create(String conversationId, int version) {
        var raw = wrapper.newDataKey();
        try {
            var wrapped = wrapper.wrap(conversationId, version, raw);
            var stored = new WrappedDataKey(conversationId, version, wrapped.wrapped(), wrapped.kekId(), Instant.now());
            if (store.insert(stored)) {
                var dek = new SecretKeySpec(raw, "AES");
                deks.put(new DekId(conversationId, version), dek);
                return new DataKey(dek, true);
            }
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
        var winner = awaitCommitted(conversationId, version);
        return new DataKey(cached(conversationId, version, () -> winner), false);
    }

    /**
     * Makes {@code version} this node's latest for the conversation, unless it already knows a later one: a seal that
     * looked up an older version concurrently cannot put it back.
     */
    void useLatest(String conversationId, int version) {
        latest.asMap().merge(conversationId, version, Math::max);
    }

    private WrappedDataKey awaitCommitted(String conversationId, int version) {
        for (var attempt = 0; ; attempt++) {
            var found = store.find(conversationId, version);
            if (found.isPresent()) {
                return found.get();
            }
            if (attempt == BACKOFF_MS.length) {
                throw new IllegalStateException(
                        "Data key version " + version + " of conversation " + conversationId + " is not committed");
            }
            try {
                sleeper.sleep(BACKOFF_MS[attempt]);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted waiting for a data key", e);
            }
        }
    }

    private SecretKey dek(String conversationId, int version) {
        return cached(
                conversationId,
                version,
                () -> store.find(conversationId, version)
                        .orElseThrow(() -> new IllegalStateException(
                                "No data key version " + version + " for conversation " + conversationId)));
    }

    /**
     * The cached data key, else the one {@code lookup} finds, unwrapped. Concurrent misses for the same key share one
     * lookup; a failure is not cached. Every failure is an IllegalStateException naming ids and the version only, so a
     * store outage makes a body unreadable rather than failing a whole page.
     */
    private SecretKey cached(String conversationId, int version, Supplier<WrappedDataKey> lookup) {
        return deks.get(new DekId(conversationId, version), id -> {
            byte[] raw;
            try {
                raw = wrapper.unwrap(lookup.get());
            } catch (IllegalStateException e) {
                throw e;
            } catch (RuntimeException e) {
                throw new IllegalStateException("Data key version " + version + " of conversation " + conversationId
                        + " could not be read (" + e.getClass().getSimpleName() + ")");
            }
            try {
                return new SecretKeySpec(raw, "AES");
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
        });
    }

    private String openLegacy(String conversationId, byte[] bodyEnc) {
        IllegalStateException failure = null;
        for (var cipher : legacy) {
            try {
                return cipher.open(conversationId, bodyEnc, AesGcmBodyCipher.KEY_VERSION);
            } catch (IllegalStateException e) {
                failure = e;
            }
        }
        throw failure;
    }
}
