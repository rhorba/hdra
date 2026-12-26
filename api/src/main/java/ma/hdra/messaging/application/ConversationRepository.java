package ma.hdra.messaging.application;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.Member;

/** Port to the conversation store (Mongo adapter). */
public interface ConversationRepository {

    Optional<Conversation> findById(String id);

    Optional<Conversation> findByDirectKey(String directKey);

    /**
     * Removes and adds members in one atomic write, only if {@code membersVersion} is still {@code expectedVersion}.
     * Other fields on the remaining members (receipt cursors) are kept. Each added member's {@code joinedSeq} is set to
     * the conversation's {@code lastSeq} inside the same write, so no send can fall between reading it and adding the
     * member; the {@code joinedSeq} passed in is ignored (database doc §2).
     *
     * @return the updated conversation, or empty when another change won the race
     */
    Optional<Conversation> changeMembers(
            String id, long expectedVersion, Set<String> remove, List<Member> add, Instant now);

    /**
     * Story 7.1: makes member {@code userId} an ADMIN in one write, only if {@code membersVersion} is still
     * {@code expectedVersion} and they are a member. The member's other fields (join point, receipt cursors) are kept.
     *
     * @return the updated conversation, or empty when another change won the race
     */
    Optional<Conversation> makeAdmin(String id, long expectedVersion, String userId, Instant now);

    /**
     * Story 5.2: sets {@code summaryEnabled} and bumps {@code updatedAt} in one write, only if the conversation is a
     * GROUP and {@code adminId} is still one of its ADMINs. Nothing else on the document is touched.
     *
     * @return the updated conversation, or empty when the guard no longer holds (the admin was removed or demoted)
     */
    Optional<Conversation> setSummaryEnabled(String id, String adminId, boolean enabled, Instant now);

    /** @throws DirectConversationExists when another request created the same DIRECT pair first. */
    Conversation insert(Conversation conversation);

    /**
     * Raises {@code userId}'s delivered cursor (and the read cursor too when {@code read}) to {@code upToSeq} with
     * {@code $max}, only if they are a member and {@code lastSeq >= upToSeq}, in one write (database doc §3.3).
     * {@code updatedAt} is left alone.
     *
     * @return true if a cursor moved
     */
    boolean advanceCursors(String id, String userId, long upToSeq, boolean read);

    /** The member's conversations, most recently updated first. */
    List<Conversation> findForMember(String userId, int limit);

    /**
     * Story 3.1: what sync needs of the member's conversations, most recently updated first: {@code lastSeq} and every
     * member's join point and receipt cursors (database doc §3.3, §3.6).
     */
    List<SyncView> findSyncViews(String userId, int limit);

    /**
     * Story 5.2: {@code userId}'s join point and receipt cursors in conversation {@code id}. Empty for a non-member or an
     * unknown or malformed id.
     */
    Optional<MemberCursors> findCursors(String id, String userId);

    /** One conversation as sync sees it. */
    record SyncView(String id, long lastSeq, List<MemberCursors> members) {}

    /** A member's join point and cursors; a cursor no receipt has set yet is null. */
    record MemberCursors(String userId, long joinedSeq, Long lastDeliveredSeq, Long lastReadSeq) {}

    /** Thrown by {@link #insert} when the unique {@code directKey} index refuses a second conversation per pair. */
    class DirectConversationExists extends RuntimeException {
        public DirectConversationExists(Throwable cause) {
            super(cause);
        }
    }
}
