package ma.hdra.messaging.adapter.crypto;

import java.time.Duration;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.application.ConversationKeyStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Story 4.2: rotating a conversation's data key, and re-wrapping every data key after the master key is rotated
 * ({@code HDRA_MASTER_KEY_PREVIOUS} set to the old one). Old data key versions are kept, so earlier bodies still open.
 * Logs carry ids, versions and counts only.
 */
@Component
class KeyRotation implements DisposableBean {

    /**
     * {@code remaining} counts the keys still under the previous master key after the run (capped at the failures plus
     * one page): once it is 0 on every node, {@code HDRA_MASTER_KEY_PREVIOUS} can be dropped.
     */
    record RewrapResult(int rewrapped, int failed, int remaining) {}

    static final int PAGE = 100;

    /**
     * While a previous master key is configured, the rewrap repeats: during a rolling deploy, nodes not yet restarted
     * still wrap new data keys under the old master key.
     */
    static final Duration REWRAP_EVERY = Duration.ofMinutes(10);

    private static final Logger log = LoggerFactory.getLogger(KeyRotation.class);

    private record KeyId(String conversationId, int version) {}

    private final ConversationKeyStore store;
    private final KeyWrapper wrapper;
    private final MasterKeys keys;
    private final EnvelopeBodyCipher cipher;
    private ScheduledExecutorService rewraps;

    KeyRotation(ConversationKeyStore store, KeyWrapper wrapper, MasterKeys keys, EnvelopeBodyCipher cipher) {
        this.store = store;
        this.wrapper = wrapper;
        this.keys = keys;
        this.cipher = cipher;
    }

    /**
     * Gives the conversation a fresh data key one version above its latest; new bodies are sealed under it (at once on
     * this node, within {@link EnvelopeBodyCipher#LATEST_TTL} on others). If a concurrent rotation stored that version
     * first, its key is adopted.
     *
     * @return the new latest version
     */
    int rotate(String conversationId) {
        var next = store.latest(conversationId).map(key -> key.version() + 1).orElse(EnvelopeBodyCipher.FIRST_VERSION);
        var created = cipher.create(conversationId, next).created();
        cipher.useLatest(conversationId, next);
        if (created) {
            log.info("Rotated data key: conversationId={} version={}", conversationId, next);
        } else {
            log.info(
                    "Data key rotation adopted a concurrent rotation's key: conversationId={} version={}",
                    conversationId,
                    next);
        }
        return next;
    }

    /**
     * Moves every data key still wrapped under the previous master key to the current one. Each move is conditional on
     * the key still being under the previous master key, so several nodes can run this at once. A key that cannot be
     * moved is counted as failed and left alone; the run ends when a pass neither moves a key nor finds a new failure.
     */
    RewrapResult rewrapAll() {
        var previous = keys.previousKekId();
        if (previous.isEmpty()) {
            return new RewrapResult(0, 0, 0);
        }
        var previousKekId = previous.get();
        var rewrapped = 0;
        Set<KeyId> failed = new HashSet<>();
        while (true) {
            // Failed keys stay under the previous master key; asking for that many more keeps them from filling a page.
            var page = store.wrappedBy(previousKekId, PAGE + failed.size());
            var moved = 0;
            var failedBefore = failed.size();
            for (var key : page) {
                var id = new KeyId(key.conversationId(), key.version());
                if (failed.contains(id)) {
                    continue;
                }
                byte[] dek = null;
                try {
                    dek = wrapper.unwrap(key);
                    var wrapped = wrapper.wrap(key.conversationId(), key.version(), dek);
                    if (store.rewrap(
                            key.conversationId(), key.version(), previousKekId, wrapped.wrapped(), wrapped.kekId())) {
                        rewrapped++;
                    }
                    // Either way it has left the work list: re-wrapped here, or by another node.
                    moved++;
                } catch (RuntimeException e) {
                    failed.add(id);
                    log.warn(
                            "Data key not re-wrapped, left under the previous master key: conversationId={} version={}"
                                    + " cause={}",
                            key.conversationId(),
                            key.version(),
                            e.getClass().getSimpleName());
                } finally {
                    if (dek != null) {
                        Arrays.fill(dek, (byte) 0);
                    }
                }
            }
            // Each pass either moves a key or finds a new failure, so the run ends even if every key is corrupt.
            if (moved == 0 && failed.size() == failedBefore) {
                break;
            }
        }
        var remaining = store.wrappedBy(previousKekId, PAGE + failed.size()).size();
        log.info(
                "Master key rewrap done: rewrapped={} failed={} remaining={} from={} to={}",
                rewrapped,
                failed.size(),
                remaining,
                previousKekId,
                keys.currentKekId());
        return new RewrapResult(rewrapped, failed.size(), remaining);
    }

    /**
     * When a master key rotation is in progress, re-wraps in the background once the app is up and every
     * {@link #REWRAP_EVERY} after that. A failed run is logged and the next one still happens.
     */
    @EventListener(ApplicationReadyEvent.class)
    synchronized void startRewraps() {
        if (keys.previousKekId().isEmpty() || rewraps != null) {
            return;
        }
        rewraps = Executors.newSingleThreadScheduledExecutor(
                Thread.ofVirtual().name("key-rewrap").factory());
        rewraps.scheduleWithFixedDelay(this::rewrapLogged, 0, REWRAP_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public synchronized void destroy() {
        if (rewraps != null) {
            rewraps.shutdownNow();
            rewraps = null;
        }
    }

    private void rewrapLogged() {
        try {
            rewrapAll();
        } catch (RuntimeException e) {
            // The exception's message is not logged: a driver error could echo document content.
            log.error("Master key rewrap failed: {}", e.getClass().getName());
        }
    }
}
