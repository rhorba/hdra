package ma.hdra.jobs.adapter.batch;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.dao.DuplicateKeyException;

/**
 * Story 5.3: starts both cleanup jobs for one night. Every pod may call it; M013's unique indexes and Batch's own checks
 * let one pod run each job and turn every other start into a skip. A run left marked running by a pod that died (no
 * update for {@code hdra.jobs.stale-after}) is recovered first, so it can restart. One job failing never stops the
 * other. Logs carry job names, counts and statuses only.
 */
class CleanupScheduler {

    private static final Logger log = LoggerFactory.getLogger(CleanupScheduler.class);

    /** What one start came to. */
    enum Outcome {
        COMPLETED,
        FAILED,
        ALREADY_COMPLETE,
        ALREADY_RUNNING,
        ERROR
    }

    private final JobOperator operator;
    private final JobRepository repository;
    private final List<Job> jobs;
    private final JobsProperties properties;
    private final Clock clock;

    CleanupScheduler(
            JobOperator operator, JobRepository repository, List<Job> jobs, JobsProperties properties, Clock clock) {
        this.operator = operator;
        this.repository = repository;
        this.jobs = jobs;
        this.properties = properties;
        this.clock = clock;
    }

    /** Tonight's run of every job, in order. */
    List<Outcome> runNightly() {
        var runDate = LocalDate.now(clock.withZone(ZoneId.of(properties.zone())));
        return jobs.stream().map(job -> run(job, runDate)).toList();
    }

    Outcome run(Job job, LocalDate runDate) {
        try {
            recoverStale(job.getName());
            var execution = operator.start(job, parameters(runDate));
            return report(job.getName(), execution);
        } catch (JobInstanceAlreadyCompleteException e) {
            log.debug("Cleanup job {} already completed for {}", job.getName(), runDate);
            return Outcome.ALREADY_COMPLETE;
        } catch (JobExecutionAlreadyRunningException | DuplicateKeyException e) {
            // Another pod is running it (or won the race to create tonight's instance or execution).
            log.info("Cleanup job {} for {} is running elsewhere; skipped", job.getName(), runDate);
            return Outcome.ALREADY_RUNNING;
        } catch (Exception e) {
            // The trace is Batch's and the job repository's; the jobs handle no message content or user ids.
            log.error("Cleanup job {} for {} could not start", job.getName(), runDate, e);
            return Outcome.ERROR;
        }
    }

    static JobParameters parameters(LocalDate runDate) {
        return new JobParametersBuilder()
                .addString(RunDate.PARAMETER, runDate.toString())
                .toJobParameters();
    }

    /** Batch stamps {@code lastUpdated} with the JVM's local time, so it is compared in that time too. */
    private void recoverStale(String jobName) {
        var staleBefore = LocalDateTime.now(clock).minus(properties.staleAfter());
        for (var execution : repository.findRunningJobExecutions(jobName)) {
            var lastUpdated =
                    execution.getLastUpdated() != null ? execution.getLastUpdated() : execution.getCreateTime();
            if (lastUpdated != null && lastUpdated.isBefore(staleBefore)) {
                log.warn(
                        "Cleanup job {} execution {} has not moved for over {}; marking it failed",
                        jobName,
                        execution.getId(),
                        properties.staleAfter());
                operator.recover(execution);
            }
        }
    }

    private static Outcome report(String jobName, JobExecution execution) {
        long read = 0;
        long written = 0;
        long filtered = 0;
        for (var step : execution.getStepExecutions()) {
            read += step.getReadCount();
            written += step.getWriteCount();
            filtered += step.getFilterCount();
        }
        // Batch stamps local date-times in the JVM's zone; placed in it, a run across a DST change measures right.
        var zone = ZoneId.systemDefault();
        var took = execution.getStartTime() != null && execution.getEndTime() != null
                ? Duration.between(
                        execution.getStartTime().atZone(zone),
                        execution.getEndTime().atZone(zone))
                : Duration.ZERO;
        if (execution.getStatus() == BatchStatus.COMPLETED) {
            log.info(
                    "Cleanup job {} completed in {}: read {}, checked {}, filtered {}",
                    jobName,
                    took,
                    read,
                    written,
                    filtered);
            return Outcome.COMPLETED;
        }
        var cause = execution.getAllFailureExceptions().stream()
                .findFirst()
                .map(t -> t.getClass().getName())
                .orElse("none");
        log.warn(
                "Cleanup job {} ended {} after {}: read {}, cause {}",
                jobName,
                execution.getStatus(),
                took,
                read,
                cause);
        return Outcome.FAILED;
    }
}
