package ma.hdra.users.application;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import ma.hdra.users.domain.UserSummary;

public interface UserRepository {

    /** Inserts or updates the user; {@code createdAt} is set once. A null email removes a stored one. */
    void upsert(String id, String name, String nameLower, String email, Instant now);

    /** The ids among {@code ids} that exist. */
    Set<String> existing(Collection<String> ids);

    /** Name by id, for the ids among {@code ids} that exist. */
    Map<String, String> namesOf(Collection<String> ids);

    /** Users whose lower-cased name starts with {@code prefixLower}, except {@code excludeId}, by name. */
    List<UserSummary> searchByNamePrefix(String prefixLower, String excludeId, int limit);
}
