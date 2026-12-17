package ma.hdra.shared.flags;

import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Story 5.1: what a {@code platform-admin} does to flags. Reads go straight to the store, not the cache, so the admin
 * sees what is saved; every save goes through {@link #changed()}.
 */
class FlagAdmin {

    private static final Logger log = LoggerFactory.getLogger(FlagAdmin.class);

    private final FlagStore store;
    private final FeatureFlags flags;
    private final Clock clock;

    FlagAdmin(FlagStore store, FeatureFlags flags, Clock clock) {
        this.store = store;
        this.flags = flags;
        this.clock = clock;
    }

    /** Every flag as stored now, sorted by name. */
    List<FeatureFlag> all() {
        return store.findAll().stream()
                .sorted(Comparator.comparing(FeatureFlag::name))
                .toList();
    }

    /**
     * Creates or replaces {@code name}, stamped now (to the millisecond, as Mongo keeps it); a {@code null} allow-list
     * means none. Logged at INFO with {@code actor} (the admin's subject) as the audit record; the allow-list is logged
     * as a count, never its user ids.
     */
    FeatureFlag save(String actor, String name, boolean enabled, int percent, Set<String> allowUsers) {
        var flag = new FeatureFlag(
                name, enabled, percent, allowUsers, clock.instant().truncatedTo(ChronoUnit.MILLIS));
        store.save(flag);
        log.info(
                "Flag saved: name={} enabled={} percent={} allowUsers={} by={}",
                flag.name(),
                flag.enabled(),
                flag.percent(),
                flag.allowUsers().size(),
                actor);
        changed();
        return flag;
    }

    /**
     * The one place a saved change is announced. Today it drops this pod's cached flags; other pods catch up within
     * the cache TTL until a cross-pod broadcast hooks in here.
     */
    void changed() {
        flags.invalidate();
    }
}
