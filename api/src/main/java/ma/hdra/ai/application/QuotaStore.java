package ma.hdra.ai.application;

import java.time.Duration;

/** Story 5.2: shared counters for {@link DailyQuota} (Redis), so a user's allowance is the same on every node. */
public interface QuotaStore {

    /**
     * Adds one to {@code key} only while it is below {@code limit}, in one atomic step; a new key expires after
     * {@code ttl}. A refused attempt changes nothing, so the count never passes the limit and a refund always gives a
     * usable summary back.
     *
     * @return true if counted, false when the key was already at the limit
     * @throws RuntimeException when the store cannot be reached
     */
    boolean tryIncrement(String key, Duration ttl, int limit);

    /**
     * Takes one back from {@code key}.
     *
     * @throws RuntimeException when the store cannot be reached
     */
    void decrement(String key);
}
