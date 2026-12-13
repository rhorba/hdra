package ma.hdra.messaging.adapter.crypto;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import ma.hdra.messaging.application.ConversationKeyStore;

/**
 * An in-memory key store that counts its reads. {@link #loseNextInsert} simulates losing the insert race to a key whose
 * write the duplicate check sees before majority reads do.
 */
class FakeKeyStore implements ConversationKeyStore {

    private final Map<String, WrappedDataKey> keys = new LinkedHashMap<>();
    private WrappedDataKey winner;
    private int hiddenReads;
    int finds;
    int latests;
    int inserts;
    int wrappedByCalls;
    /** Thrown by find while set, as a store outage would. */
    RuntimeException findFailure;
    /** Runs inside every find, holding the store's lock. */
    Runnable onFind = () -> {};
    /** Conversations whose rewrap throws. */
    final java.util.Set<String> rewrapFailures = new java.util.HashSet<>();

    /** The next insert of the winner's conversation and version fails; finds see it only after {@code hiddenReads}. */
    synchronized void loseNextInsert(WrappedDataKey winner, int hiddenReads) {
        this.winner = winner;
        this.hiddenReads = hiddenReads;
    }

    synchronized void put(WrappedDataKey key) {
        keys.put(id(key.conversationId(), key.version()), key);
    }

    synchronized List<WrappedDataKey> all() {
        return List.copyOf(keys.values());
    }

    @Override
    public synchronized Optional<WrappedDataKey> find(String conversationId, int version) {
        finds++;
        onFind.run();
        if (findFailure != null) {
            throw findFailure;
        }
        if (isWinner(conversationId, version) && hiddenReads-- > 0) {
            return Optional.empty();
        }
        if (isWinner(conversationId, version)) {
            put(winner);
            winner = null;
        }
        return Optional.ofNullable(keys.get(id(conversationId, version)));
    }

    @Override
    public synchronized Optional<WrappedDataKey> latest(String conversationId) {
        latests++;
        return keys.values().stream()
                .filter(k -> k.conversationId().equals(conversationId))
                .max(Comparator.comparingInt(WrappedDataKey::version));
    }

    @Override
    public synchronized boolean insert(WrappedDataKey key) {
        inserts++;
        if (isWinner(key.conversationId(), key.version())) {
            return false;
        }
        return keys.putIfAbsent(id(key.conversationId(), key.version()), key) == null;
    }

    @Override
    public synchronized List<WrappedDataKey> wrappedBy(String kekId, int limit) {
        wrappedByCalls++;
        var found = new ArrayList<WrappedDataKey>();
        for (var key : keys.values()) {
            if (found.size() < limit && kekId.equals(key.kekId())) {
                found.add(key);
            }
        }
        return found;
    }

    @Override
    public synchronized boolean rewrap(
            String conversationId, int version, String expectedKekId, byte[] newWrapped, String newKekId) {
        if (rewrapFailures.contains(conversationId)) {
            throw new IllegalStateException("store refused the rewrap");
        }
        var key = keys.get(id(conversationId, version));
        if (key == null || !key.kekId().equals(expectedKekId)) {
            return false;
        }
        put(new WrappedDataKey(conversationId, version, newWrapped, newKekId, key.createdAt()));
        return true;
    }

    private boolean isWinner(String conversationId, int version) {
        return winner != null && winner.conversationId().equals(conversationId) && winner.version() == version;
    }

    private static String id(String conversationId, int version) {
        return conversationId + "|" + version;
    }
}
