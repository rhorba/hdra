package ma.hdra.shared.ratelimit;

import io.github.bucket4j.BucketConfiguration;
import io.github.bucket4j.ConsumptionProbe;

/** Buckets shared by every node. Any exception means "unavailable right now": the caller falls back to this node. */
@FunctionalInterface
interface RemoteBuckets {

    /**
     * Takes one token from the bucket at {@code key}, creating it with {@code configuration} when missing, and
     * replacing a stored configuration whose version is below {@code version}.
     */
    ConsumptionProbe tryConsume(String key, BucketConfiguration configuration, long version);
}
