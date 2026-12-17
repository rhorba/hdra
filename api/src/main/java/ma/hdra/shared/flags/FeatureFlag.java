package ma.hdra.shared.flags;

import java.time.Instant;
import java.util.Set;

/**
 * One {@code featureFlags} document.
 *
 * @param name the flag's id, e.g. {@code ai-summary}
 * @param enabled off means off for everyone, allow-listed users included
 * @param percent share of users (0..100) whose bucket puts them in the rollout
 * @param allowUsers user ids that get the flag whatever the percent
 * @param updatedAt when the flag last changed
 */
public record FeatureFlag(String name, boolean enabled, int percent, Set<String> allowUsers, Instant updatedAt) {

    public FeatureFlag {
        allowUsers = allowUsers == null ? Set.of() : Set.copyOf(allowUsers);
    }
}
