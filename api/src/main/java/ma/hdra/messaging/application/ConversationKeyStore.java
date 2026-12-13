package ma.hdra.messaging.application;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

/**
 * Story 4.2: per-conversation data keys, stored only wrapped under a master key (database doc §3.4). A key is never
 * changed once stored, except to be re-wrapped under a newer master key; {@code version} starts at 2 because key
 * version 1 is the master key itself.
 */
public interface ConversationKeyStore {

    /** Compares the wrapped key by content; {@code toString} shows only its length. */
    record WrappedDataKey(String conversationId, int version, byte[] wrapped, String kekId, Instant createdAt) {

        @Override
        public boolean equals(Object other) {
            return other instanceof WrappedDataKey that
                    && version == that.version
                    && conversationId.equals(that.conversationId)
                    && Arrays.equals(wrapped, that.wrapped)
                    && kekId.equals(that.kekId)
                    && createdAt.equals(that.createdAt);
        }

        @Override
        public int hashCode() {
            var hash = conversationId.hashCode();
            hash = 31 * hash + version;
            hash = 31 * hash + Arrays.hashCode(wrapped);
            hash = 31 * hash + kekId.hashCode();
            return 31 * hash + createdAt.hashCode();
        }

        @Override
        public String toString() {
            return "WrappedDataKey[conversationId=" + conversationId + ", version=" + version + ", wrapped="
                    + (wrapped == null ? 0 : wrapped.length) + " bytes, kekId=" + kekId + ", createdAt=" + createdAt
                    + "]";
        }
    }

    Optional<WrappedDataKey> find(String conversationId, int version);

    /** The conversation's highest key version, if it has any. */
    Optional<WrappedDataKey> latest(String conversationId);

    /** @return false if this conversation already has a key with this version (the caller lost a race) */
    boolean insert(WrappedDataKey key);

    /** At most {@code limit} keys still wrapped under {@code kekId}: the work list of a master key rotation. */
    List<WrappedDataKey> wrappedBy(String kekId, int limit);

    /**
     * Replaces the wrapping only while the key is still wrapped under {@code expectedKekId}, so two rotations cannot
     * overwrite each other.
     *
     * @return true if the key matched and was re-wrapped
     */
    boolean rewrap(String conversationId, int version, String expectedKekId, byte[] newWrapped, String newKekId);
}
