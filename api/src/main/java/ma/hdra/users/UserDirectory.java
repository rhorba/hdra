package ma.hdra.users;

import java.util.Collection;
import java.util.Map;
import java.util.Set;
import org.springframework.security.oauth2.jwt.Jwt;

/** Story 3.0, public API: record who signed in, and tell which user ids nobody has signed in as. */
public interface UserDirectory {

    /**
     * Records the token's subject with its display name and email. Best effort: a failed write is logged and never
     * fails the caller's request; repeats within the hour are skipped on this node.
     */
    void record(Jwt token);

    /** The ids in {@code ids} that no user has signed in as. Empty when all are known. */
    Set<String> unknown(Collection<String> ids);

    /** Story 3.3: display names of the known ids among {@code ids}; unknown ids are absent from the map. */
    Map<String, String> namesOf(Collection<String> ids);
}
