package ma.hdra.messaging.domain;

import java.time.Instant;

/** One member of a conversation; {@code userId} is the Keycloak subject. */
public record Member(String userId, MemberRole role, Instant joinedAt) {}
