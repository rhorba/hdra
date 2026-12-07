package ma.hdra.gateway;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

/** Story 2.3, the gateway's public API: whether users have a live device, and when they were last seen. */
public interface PresenceLookup {

    /** Online while any device holds a route; {@code lastSeenAt} is null for a user never seen (or not for 30 days). */
    record Status(boolean online, Instant lastSeenAt) {}

    /** One entry per distinct user, in the given order, read in one Redis round trip. */
    Map<String, Status> statusOf(Collection<String> userIds);
}
