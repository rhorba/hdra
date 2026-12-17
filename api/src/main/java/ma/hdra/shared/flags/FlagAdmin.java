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
 * sees what is saved; every save goes through {@link #changed(String)}.
 */
class FlagAdmin {

    private static final Logger log = LoggerFactory.getLogger(FlagAdmin.class);

    private final FlagStore store;
    private final FeatureFlags flags;
    private final Clock clock;
    private final FlagChangePublisher others;

    FlagAdmin(FlagStore store, FeatureFlags flags, Clock clock, FlagChangePublisher others) {
        this.store = store;
        this.flags = flags;
        this.clock = clock;
        this.others = others;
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
        changed(flag.name());
        return flag;
    }

    /**
     * The one place a saved change is announced: this pod drops its cached flags, then every pod is told over Redis.
     * The broadcast is best effort: when it fails the save still stands (a WARN is logged) and other pods catch up
     * within the cache TTL.
     */
    void changed(String name) {
        flags.invalidate();
        try {
            others.publish(name);
        } catch (RuntimeException e) {
            log.warn(
                    "Flag change not broadcast: name={} ({}: {}); other pods catch up within the cache TTL",
                    name,
                    e.getClass().getSimpleName(),
                    e.getMessage());
        }
    }
}
