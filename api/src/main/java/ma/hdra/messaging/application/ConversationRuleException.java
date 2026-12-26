package ma.hdra.messaging.application;

/** A request that breaks a conversation rule; the web adapter maps {@link Kind} to an HTTP status. */
public class ConversationRuleException extends RuntimeException {

    public enum Kind {
        INVALID,
        NOT_FOUND,
        FORBIDDEN,
        CONFLICT,
        /** Story 4.4: a transient failure; the same request may succeed when retried. */
        UNAVAILABLE
    }

    private final Kind kind;

    ConversationRuleException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    static ConversationRuleException invalid(String message) {
        return new ConversationRuleException(Kind.INVALID, message);
    }

    /** Also used for non-members, so a conversation's existence is not revealed (security doc §4). */
    static ConversationRuleException notFound() {
        return new ConversationRuleException(Kind.NOT_FOUND, "Conversation not found.");
    }

    /** Only for a caller already known to be the group's admin, who sees its members anyway. */
    static ConversationRuleException memberNotFound() {
        return new ConversationRuleException(Kind.NOT_FOUND, "That user is not in this group.");
    }

    static ConversationRuleException forbidden(String message) {
        return new ConversationRuleException(Kind.FORBIDDEN, message);
    }

    static ConversationRuleException conflict(String message) {
        return new ConversationRuleException(Kind.CONFLICT, message);
    }

    static ConversationRuleException unavailable(String message) {
        return new ConversationRuleException(Kind.UNAVAILABLE, message);
    }
}
