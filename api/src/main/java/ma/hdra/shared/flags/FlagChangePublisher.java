package ma.hdra.shared.flags;

/** Tells the other pods a flag changed, so they drop their cached flags. */
@FunctionalInterface
interface FlagChangePublisher {

    /** Announces that {@code name} changed; may throw when the broadcast cannot be sent. */
    void publish(String name);
}
