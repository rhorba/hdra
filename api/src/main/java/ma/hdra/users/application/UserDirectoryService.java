package ma.hdra.users.application;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import ma.hdra.users.UserDirectory;
import ma.hdra.users.domain.UserSummary;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

@Service
public class UserDirectoryService implements UserDirectory {

    public static final int MAX_NAME = 100;
    public static final int MAX_EMAIL = 320;
    public static final int MIN_QUERY = 2;
    public static final int MAX_QUERY = 64;
    public static final int MAX_LIMIT = 20;

    /** A user is written again after this long even if nothing changed, so a lost write heals within the hour. */
    static final Duration REFRESH = Duration.ofHours(1);

    /** Bounds the recently-recorded map; past it the map starts over (each user then costs one more write). */
    static final int MAX_REMEMBERED = 10_000;

    private static final Logger log = LoggerFactory.getLogger(UserDirectoryService.class);

    private record Recorded(String name, String email, Instant at) {}

    private final UserRepository users;
    private final Clock clock;
    private final Map<String, Recorded> recent = new ConcurrentHashMap<>();

    @Autowired
    public UserDirectoryService(UserRepository users) {
        this(users, Clock.systemUTC());
    }

    UserDirectoryService(UserRepository users, Clock clock) {
        this.users = users;
        this.clock = clock;
    }

    @Override
    public void record(Jwt token) {
        var id = token.getSubject();
        if (id == null || id.isBlank()) {
            return;
        }
        var name = displayName(token, id);
        var email = clip(token.getClaimAsString("email"), MAX_EMAIL);
        var now = clock.instant();
        var last = recent.get(id);
        if (last != null
                && last.name().equals(name)
                && Objects.equals(last.email(), email)
                && last.at().plus(REFRESH).isAfter(now)) {
            return;
        }
        try {
            users.upsert(id, name, name.toLowerCase(Locale.ROOT), email, now);
        } catch (RuntimeException e) {
            log.warn("user record failed: {}", e.getClass().getSimpleName());
            return;
        }
        if (recent.size() >= MAX_REMEMBERED) {
            recent.clear();
        }
        recent.put(id, new Recorded(name, email, now));
    }

    @Override
    public Set<String> unknown(Collection<String> ids) {
        var asked = new LinkedHashSet<>(ids);
        if (asked.isEmpty()) {
            return Set.of();
        }
        asked.removeAll(users.existing(asked));
        return asked;
    }

    @Override
    public Map<String, String> namesOf(Collection<String> ids) {
        var asked = new LinkedHashSet<>(ids);
        return asked.isEmpty() ? Map.of() : users.namesOf(asked);
    }

    /** Story 3.0: name prefix search for the new-chat picker; never lists the caller. */
    public List<UserSummary> search(String me, String q, int limit) {
        var prefix = q == null ? "" : q.strip().toLowerCase(Locale.ROOT);
        var length = prefix.codePointCount(0, prefix.length());
        if (length < MIN_QUERY || length > MAX_QUERY) {
            throw new UserSearchException("q must be " + MIN_QUERY + " to " + MAX_QUERY + " characters.");
        }
        if (limit < 1 || limit > MAX_LIMIT) {
            throw new UserSearchException("limit must be 1 to " + MAX_LIMIT + ".");
        }
        return users.searchByNamePrefix(prefix, me, limit);
    }

    /** {@code name}, else {@code preferred_username}, else the id; trimmed and at most {@value #MAX_NAME} characters. */
    static String displayName(Jwt token, String id) {
        for (var claim : List.of("name", "preferred_username")) {
            var value = clip(token.getClaimAsString(claim), MAX_NAME);
            if (value != null) {
                return value;
            }
        }
        return clip(id, MAX_NAME);
    }

    /** Stripped, cut to {@code max} code points; null when absent or blank. */
    static String clip(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }
        var stripped = value.strip();
        if (stripped.codePointCount(0, stripped.length()) <= max) {
            return stripped;
        }
        return stripped.substring(0, stripped.offsetByCodePoints(0, max)).strip();
    }
}
