package ma.hdra.jobs.adapter.batch;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Story 5.3, system design §Sharding and cleanup.
 *
 * @param enabled schedule the jobs on this pod ({@code HDRA_JOBS_ENABLED}); off in tests, which launch them by hand
 * @param cron when both jobs start, in {@code zone}
 * @param zone the zone of {@code cron} and of the run date that names each night's job instance
 * @param deletedRetention how long a message deleted for everyone keeps its tombstone before it is removed
 * @param orphanAge how old a store object with no message must be before it is removed; far above the presign TTL, so
 *     an upload whose send is still on its way is never taken
 * @param chunkSize items read, checked and removed per transaction (S3 deletes at most 1000 keys per request)
 * @param staleAfter a run still marked running with no update for this long is taken as dead (its pod died) and
 *     recovered, so the next start can restart it
 */
@ConfigurationProperties("hdra.jobs")
public record JobsProperties(
        @DefaultValue("true") boolean enabled,
        @DefaultValue("0 30 3 * * *") String cron,
        @DefaultValue("UTC") String zone,
        @DefaultValue("30d") Duration deletedRetention,
        @DefaultValue("24h") Duration orphanAge,
        @DefaultValue("500") int chunkSize,
        @DefaultValue("2h") Duration staleAfter) {

    public JobsProperties {
        if (chunkSize < 1 || chunkSize > 1000) {
            throw new IllegalArgumentException("hdra.jobs.chunk-size must be 1..1000");
        }
        if (orphanAge.compareTo(Duration.ofHours(1)) < 0) {
            throw new IllegalArgumentException("hdra.jobs.orphan-age must be at least 1h (uploads in flight)");
        }
    }
}
