package ma.hdra.messaging.domain;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.springframework.data.annotation.Id;
import org.springframework.data.annotation.PersistenceCreator;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * A conversation and its members (system design §MongoDB collections). {@code lastSeq} only ever moves through
 * {@code $inc} (database doc §3.1); {@code directKey} makes a DIRECT conversation unique per pair (index M003).
 * {@code membersVersion} is the compare-and-set guard for member changes (absent on old documents = 0).
 * {@code summaryEnabled} is the group's AI-summary opt-in (story 5.2): off until a group ADMIN turns it on.
 */
@Document("conversations")
public record Conversation(
        @Id String id,
        ConversationType type,
        String title,
        List<Member> members,
        String directKey,
        long lastSeq,
        long membersVersion,
        boolean summaryEnabled,
        Instant createdAt,
        Instant updatedAt) {

    public static final int MAX_MEMBERS = 256;
    public static final int MAX_TITLE = 100;

    /**
     * Reads a stored conversation; {@code membersVersion} is absent on documents from before story 1.2 and means 0,
     * {@code summaryEnabled} on documents from before story 5.2 and means false.
     */
    @PersistenceCreator
    static Conversation read(
            String id,
            ConversationType type,
            String title,
            List<Member> members,
            String directKey,
            long lastSeq,
            Long membersVersion,
            Boolean summaryEnabled,
            Instant createdAt,
            Instant updatedAt) {
        return new Conversation(
                id,
                type,
                title,
                members,
                directKey,
                lastSeq,
                membersVersion == null ? 0 : membersVersion,
                Boolean.TRUE.equals(summaryEnabled),
                createdAt,
                updatedAt);
    }

    public Optional<Member> member(String userId) {
        return members.stream().filter(m -> m.userId().equals(userId)).findFirst();
    }

    /** The same key for (a, b) and (b, a). User ids cannot contain {@code '|'} (validated at the edge). */
    public static String directKey(String a, String b) {
        return Stream.of(a, b).sorted().reduce((x, y) -> x + "|" + y).orElseThrow();
    }
}
