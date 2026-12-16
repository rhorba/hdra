package ma.hdra.messaging.domain;

/** Matches the {@code messages} validator enum (M002, M010). */
public enum MessageType {
    TEXT,
    IMAGE,
    SYSTEM,
    /**
     * Story 4.4: the event that a sender deleted message {@code targetSeq} for everyone. It takes its own seq and has no
     * body.
     */
    DELETE
}
