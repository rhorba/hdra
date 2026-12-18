package ma.hdra.ai.application;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneOffset;

/**
 * Story 5.2: {@code limit} summaries per user per UTC day, counted under {@code hdra:ai:quota:{userId}:{yyyy-MM-dd}}
 * (cost control, security doc §7). A taken summary that never reached the user (the provider failed) is refunded on
 * the day it was taken, even if midnight has passed since.
 */
public class DailyQuota {

    /** Longer than a day, so a key outlives its whole day in any time zone and then goes. */
    static final Duration KEY_TTL = Duration.ofHours(48);

    /** What {@link #take} decided. */
    public sealed interface Outcome {}

    /** Counted; pass it to {@link #refund} if the summary is not delivered. */
    public record Granted(String key) implements Outcome {}

    /** Over the limit: the day's allowance comes back at the next UTC midnight, {@code retryAfter} from now. */
    public record Exhausted(Duration retryAfter) implements Outcome {}

    private final QuotaStore store;
    private final int limit;
    private final Clock clock;

    public DailyQuota(QuotaStore store, int limit, Clock clock) {
        this.store = store;
        this.limit = limit;
        this.clock = clock;
    }

    /** @throws RuntimeException when the store cannot be reached (the caller fails closed) */
    public Outcome take(String userId) {
        var now = clock.instant();
        var today = LocalDate.ofInstant(now, ZoneOffset.UTC);
        var key = "hdra:ai:quota:" + userId + ":" + today;
        if (store.tryIncrement(key, KEY_TTL, limit)) {
            return new Granted(key);
        }
        var midnight = today.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        long millis = Duration.between(now, midnight).toMillis();
        // Whole seconds, rounded up, never 0: Retry-After 0 would invite an immediate retry that is refused again.
        return new Exhausted(Duration.ofSeconds(Math.max(1, (millis + 999) / 1000)));
    }

    /** @throws RuntimeException when the store cannot be reached */
    public void refund(Granted granted) {
        store.decrement(granted.key());
    }
}
