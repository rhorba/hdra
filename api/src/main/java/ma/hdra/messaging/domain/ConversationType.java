package ma.hdra.messaging.domain;

/** DIRECT is exactly two members, one per pair; GROUP is 2–256 members with roles (system design §1). */
public enum ConversationType {
    DIRECT,
    GROUP
}
