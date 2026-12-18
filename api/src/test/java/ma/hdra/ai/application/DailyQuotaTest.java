package ma.hdra.ai.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import ma.hdra.ai.application.DailyQuota.Exhausted;
import ma.hdra.ai.application.DailyQuota.Granted;
import org.junit.jupiter.api.Test;

/** Story 5.2: ten summaries per user per UTC day, counted in a shared store. */
class DailyQuotaTest {

    final FakeStore store = new FakeStore();

    @Test
    void grantsUpToTheLimitThenTellsHowLongUntilUtcMidnight() {
        var quota = quotaAt("2026-12-18T22:59:30Z", 3);

        for (int i = 0; i < 3; i++) {
            assertThat(quota.take("amina")).isInstanceOf(Granted.class);
        }
        var over = quota.take("amina");

        assertThat(over).isEqualTo(new Exhausted(Duration.ofSeconds(3_630)));
        assertThat(store.counts)
                .as("a refused take counts nothing")
                .containsEntry("hdra:ai:quota:amina:2026-12-18", 3L);
        assertThat(store.ttls).containsEntry("hdra:ai:quota:amina:2026-12-18", DailyQuota.KEY_TTL);
    }

    @Test
    void eachUserHasTheirOwnAllowance() {
        var quota = quotaAt("2026-12-18T10:00:00Z", 1);

        assertThat(quota.take("amina")).isInstanceOf(Granted.class);
        assertThat(quota.take("youssef")).isInstanceOf(Granted.class);
        assertThat(quota.take("amina")).isInstanceOf(Exhausted.class);
    }

    @Test
    void aRefundGivesTheSummaryBackOnTheDayItWasTaken() {
        var quota = quotaAt("2026-12-18T23:59:59Z", 1);
        var granted = (Granted) quota.take("amina");

        quotaAt("2026-12-19T00:00:01Z", 1).refund(granted);

        assertThat(store.counts).containsEntry("hdra:ai:quota:amina:2026-12-18", 0L);
        assertThat(quota.take("amina")).isInstanceOf(Granted.class);
    }

    @Test
    void afterRefusedAttemptsARefundStillGivesOneSummaryBack() {
        var quota = quotaAt("2026-12-18T10:00:00Z", 10);
        Granted last = null;
        for (int i = 0; i < 10; i++) {
            last = (Granted) quota.take("amina");
        }
        for (int i = 0; i < 5; i++) {
            assertThat(quota.take("amina")).isInstanceOf(Exhausted.class);
        }

        quota.refund(last);

        assertThat(quota.take("amina")).isInstanceOf(Granted.class);
        assertThat(quota.take("amina")).isInstanceOf(Exhausted.class);
    }

    @Test
    void aNewUtcDayStartsAFreshAllowance() {
        assertThat(quotaAt("2026-12-18T23:59:59Z", 1).take("amina")).isInstanceOf(Granted.class);
        var lastSecond = quotaAt("2026-12-18T23:59:59.500Z", 1).take("amina");

        assertThat(lastSecond).as("never Retry-After 0").isEqualTo(new Exhausted(Duration.ofSeconds(1)));
        assertThat(quotaAt("2026-12-19T00:00:00Z", 1).take("amina")).isInstanceOf(Granted.class);
    }

    private DailyQuota quotaAt(String instant, int limit) {
        return new DailyQuota(store, limit, Clock.fixed(Instant.parse(instant), ZoneOffset.UTC));
    }

    static final class FakeStore implements QuotaStore {

        final Map<String, Long> counts = new HashMap<>();
        final Map<String, Duration> ttls = new HashMap<>();

        @Override
        public boolean tryIncrement(String key, Duration ttl, int limit) {
            if (counts.getOrDefault(key, 0L) >= limit) {
                return false;
            }
            ttls.putIfAbsent(key, ttl);
            counts.merge(key, 1L, Long::sum);
            return true;
        }

        @Override
        public void decrement(String key) {
            counts.merge(key, -1L, Long::sum);
        }
    }
}
