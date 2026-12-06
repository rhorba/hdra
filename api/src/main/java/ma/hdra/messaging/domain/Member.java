package ma.hdra.messaging.domain;

import java.time.Instant;
import org.springframework.data.annotation.PersistenceCreator;

/**
 * One member of a conversation; {@code userId} is the Keycloak subject. {@code joinedSeq} is the conversation's
 * {@code lastSeq} when the member was added: they see only messages with a higher seq (database doc §3.6).
 */
public record Member(String userId, MemberRole role, Instant joinedAt, long joinedSeq) {

    /** A member present from the start of the conversation: sees every message. */
    public static Member founding(String userId, MemberRole role, Instant joinedAt) {
        return new Member(userId, role, joinedAt, 0);
    }

    /** Reads a stored member; {@code joinedSeq} is absent only on documents M005 has not backfilled yet, and means 0. */
    @PersistenceCreator
    static Member read(String userId, MemberRole role, Instant joinedAt, Long joinedSeq) {
        return new Member(userId, role, joinedAt, joinedSeq == null ? 0 : joinedSeq);
    }
}
