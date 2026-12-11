package ma.hdra.media.application;

/** A media request that breaks a rule; the web adapter maps {@link Kind} to an HTTP status. */
public class MediaRuleException extends RuntimeException {

    public enum Kind {
        INVALID,
        NOT_FOUND
    }

    private final Kind kind;

    MediaRuleException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    static MediaRuleException invalid(String message) {
        return new MediaRuleException(Kind.INVALID, message);
    }

    /** Also used for non-members and malformed ids, so a conversation's existence is not revealed (security doc §1). */
    static MediaRuleException notFound() {
        return new MediaRuleException(Kind.NOT_FOUND, "Conversation not found.");
    }

    /** Only ever said to a member: they may know whether something was uploaded to their conversation. */
    static MediaRuleException mediaNotFound() {
        return new MediaRuleException(Kind.NOT_FOUND, "Media not found.");
    }
}
