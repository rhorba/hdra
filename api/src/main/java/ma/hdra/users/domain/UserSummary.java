package ma.hdra.users.domain;

/** What a directory search returns about a user: never the email (security doc §1). */
public record UserSummary(String id, String name) {}
