package ma.hdra.jobs.adapter.batch;

import java.time.Clock;
import java.util.List;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBooleanProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Story 5.3: the nightly trigger, only where {@code hdra.jobs.enabled} is true (off in tests, which call
 * {@link CleanupScheduler} directly). Jobs run on the scheduler's thread, one after the other.
 */
@Configuration(proxyBeanMethods = false)
class SchedulingConfig {

    @Bean
    CleanupScheduler cleanupScheduler(
            JobOperator jobOperator, JobRepository jobRepository, List<Job> jobs, JobsProperties properties) {
        return new CleanupScheduler(jobOperator, jobRepository, jobs, properties, Clock.systemUTC());
    }

    @Configuration(proxyBeanMethods = false)
    @EnableScheduling
    @ConditionalOnBooleanProperty("hdra.jobs.enabled")
    static class Nightly {

        private final CleanupScheduler scheduler;

        Nightly(CleanupScheduler scheduler) {
            this.scheduler = scheduler;
        }

        @Scheduled(cron = "${hdra.jobs.cron}", zone = "${hdra.jobs.zone}")
        void run() {
            scheduler.runNightly();
        }
    }
}
