/**
 * Feature flags (story 5.1, system design "Feature flags and rollouts"): {@link ma.hdra.shared.flags.FeatureFlags}
 * answers whether a flag is on for a user, by allow-list or a stable percentage bucket (hash of the user id), from the
 * {@code featureFlags} collection.
 */
@org.springframework.modulith.NamedInterface("flags")
package ma.hdra.shared.flags;
