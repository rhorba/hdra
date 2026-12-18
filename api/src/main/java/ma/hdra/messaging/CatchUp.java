package ma.hdra.messaging;

import java.util.List;

/**
 * Story 5.2, public API: what a member of a group has not read yet, for the AI catch-up summary (ADR-6). Messaging keeps
 * its own rules here: a non-member, a removed member, an unknown or malformed id are all {@link Refused.Kind#NOT_FOUND}
 * with the same detail as every other conversation route (security doc §1); a DIRECT conversation, or a group that has
 * not opted in, is {@link Refused.Kind#CONFLICT}.
 */
public interface CatchUp {

    /** The newest unread messages considered; older unread ones are left out (ADR-6). */
    int MAX_MESSAGES = 200;

    /**
     * Only checks: the caller is a member and the conversation is a GROUP with summaries on. Reads no message.
     *
     * @return the conversation's id as stored, safe to log (the argument comes from the request path)
     * @throws Refused when either check fails
     */
    String ensureSummarisable(String userId, String conversationId);

    /**
     * The same checks, then the caller's unread TEXT messages, oldest first: those after both their read cursor and
     * their join point (database doc §3.6) up to the conversation's {@code lastSeq}, among the newest
     * {@link #MAX_MESSAGES} messages there. Images, system messages, delete events, deleted messages and bodies that do
     * not open are left out. Bodies are decrypted in memory only.
     *
     * @param afterSeq when not null, used instead of the read cursor (the client snapshots its cursor when it opens the
     *     conversation, then marks it read); never earlier than the join point, so it exposes nothing new
     * @throws Refused when a check fails
     */
    Window unread(String userId, String conversationId, Long afterSeq);

    /** One readable message. Its text is never printed. */
    record Line(long seq, String senderId, String text) {

        @Override
        public String toString() {
            return "Line[seq=" + seq + ", senderId=" + senderId + ", text=" + text.length() + " chars]";
        }
    }

    /** Oldest first; empty when nothing readable is unread. */
    record Window(List<Line> lines) {

        public Window {
            lines = List.copyOf(lines);
        }
    }

    /** A request the conversation's rules refuse; the message is the problem detail. */
    final class Refused extends RuntimeException {

        public enum Kind {
            NOT_FOUND,
            CONFLICT
        }

        private final Kind kind;

        private Refused(Kind kind, String message) {
            super(message, null, false, false);
            this.kind = kind;
        }

        public Kind kind() {
            return kind;
        }

        /** The same detail every conversation route gives an outsider. */
        public static Refused notFound() {
            return new Refused(Kind.NOT_FOUND, "Conversation not found.");
        }

        public static Refused direct() {
            return new Refused(Kind.CONFLICT, "A direct conversation has no summary.");
        }

        public static Refused summaryOff() {
            return new Refused(Kind.CONFLICT, "Summaries are off for this group.");
        }
    }
}
