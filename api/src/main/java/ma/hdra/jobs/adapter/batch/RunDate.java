package ma.hdra.jobs.adapter.batch;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * Story 5.3: each night's run is named by its date ({@code runDate}, the one identifying job parameter), and every
 * cutoff counts back from that date's midnight, not from the clock. A run restarted later that day therefore checks
 * exactly the items the failed run would have.
 */
final class RunDate {

    static final String PARAMETER = "runDate";

    private RunDate() {}

    /** Items older than this are taken: {@code runDate}'s start in {@code zone}, minus {@code age}. */
    static Instant cutoff(String runDate, String zone, Duration age) {
        return LocalDate.parse(runDate)
                .atStartOfDay(ZoneId.of(zone))
                .toInstant()
                .minus(age);
    }
}
