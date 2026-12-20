package ma.hdra.jobs.adapter.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.launch.JobExecutionAlreadyRunningException;
import org.springframework.batch.core.launch.JobInstanceAlreadyCompleteException;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.StepExecution;
import org.springframework.dao.DuplicateKeyException;

/** Story 5.3: how the nightly trigger turns each start into an outcome, and when it recovers a dead run. */
class CleanupSchedulerTest {

    static final ZoneId LOCAL = ZoneId.systemDefault();
    final Clock clock = Clock.fixed(Instant.parse("2026-12-20T03:30:00Z"), LOCAL);
    final JobOperator operator = mock(JobOperator.class);
    final JobRepository repository = mock(JobRepository.class);
    final Job messagesJob = job("deletedMessagesJob");
    final Job mediaJob = job("orphanMediaJob");
    final CleanupScheduler scheduler = new CleanupScheduler(
            operator,
            repository,
            List.of(messagesJob, mediaJob),
            CleanupStepsTest.properties(500, Duration.ofHours(24)),
            clock);

    static Job job(String name) {
        var job = mock(Job.class);
        when(job.getName()).thenReturn(name);
        return job;
    }

    static JobExecution execution(BatchStatus status) {
        var execution = mock(JobExecution.class);
        var step = mock(StepExecution.class);
        when(step.getReadCount()).thenReturn(3L);
        when(step.getWriteCount()).thenReturn(2L);
        when(step.getFilterCount()).thenReturn(1L);
        when(execution.getStatus()).thenReturn(status);
        when(execution.getStepExecutions()).thenReturn(List.of(step));
        when(execution.getStartTime()).thenReturn(LocalDateTime.now());
        when(execution.getEndTime()).thenReturn(LocalDateTime.now());
        when(execution.getAllFailureExceptions()).thenReturn(List.of(new IllegalStateException("boom")));
        return execution;
    }

    @Test
    void bothJobsRunForTonightsDateAndAFailureDoesNotStopTheOther() throws Exception {
        var messages = execution(BatchStatus.FAILED);
        var media = execution(BatchStatus.COMPLETED);
        var tonight = CleanupScheduler.parameters(LocalDate.of(2026, 12, 20));
        when(operator.start(messagesJob, tonight)).thenReturn(messages);
        when(operator.start(mediaJob, tonight)).thenReturn(media);

        assertThat(scheduler.runNightly())
                .containsExactly(CleanupScheduler.Outcome.FAILED, CleanupScheduler.Outcome.COMPLETED);
    }

    @Test
    void theRunDateIsTheDateInTheConfiguredZone() throws Exception {
        var justBeforeUtcMidnight = Clock.fixed(Instant.parse("2026-12-20T23:30:00Z"), LOCAL);
        var casablanca = new JobsProperties(
                true,
                "0 30 3 * * *",
                "Africa/Casablanca",
                Duration.ofDays(30),
                Duration.ofHours(24),
                500,
                Duration.ofHours(2));
        var completed = execution(BatchStatus.COMPLETED);
        when(operator.start(any(Job.class), any(JobParameters.class))).thenReturn(completed);

        new CleanupScheduler(
                        operator,
                        repository,
                        List.of(messagesJob),
                        CleanupStepsTest.properties(500, Duration.ofHours(24)),
                        justBeforeUtcMidnight)
                .runNightly();
        new CleanupScheduler(operator, repository, List.of(mediaJob), casablanca, justBeforeUtcMidnight).runNightly();

        verify(operator).start(messagesJob, CleanupScheduler.parameters(LocalDate.of(2026, 12, 20)));
        verify(operator).start(mediaJob, CleanupScheduler.parameters(LocalDate.of(2026, 12, 21)));
    }

    @Test
    void startsThatLoseToAnotherPodOrToAnEarlierRunAreSkips() throws Exception {
        var night = LocalDate.of(2026, 12, 20);
        when(operator.start(any(Job.class), any(JobParameters.class)))
                .thenThrow(new JobInstanceAlreadyCompleteException("done"))
                .thenThrow(new JobExecutionAlreadyRunningException("running"))
                .thenThrow(new DuplicateKeyException("E11000"))
                .thenThrow(new IllegalStateException("store down"));

        assertThat(scheduler.run(messagesJob, night)).isEqualTo(CleanupScheduler.Outcome.ALREADY_COMPLETE);
        assertThat(scheduler.run(messagesJob, night)).isEqualTo(CleanupScheduler.Outcome.ALREADY_RUNNING);
        assertThat(scheduler.run(messagesJob, night)).isEqualTo(CleanupScheduler.Outcome.ALREADY_RUNNING);
        assertThat(scheduler.run(messagesJob, night)).isEqualTo(CleanupScheduler.Outcome.ERROR);
    }

    @Test
    void onlyARunUntouchedForLongerThanStaleAfterIsRecovered() throws Exception {
        var now = LocalDateTime.now(clock);
        var stale = mock(JobExecution.class);
        when(stale.getLastUpdated()).thenReturn(now.minusHours(3));
        var busy = mock(JobExecution.class);
        when(busy.getLastUpdated()).thenReturn(now.minusMinutes(10));
        var neverUpdated = mock(JobExecution.class);
        when(neverUpdated.getCreateTime()).thenReturn(now.minusHours(5));
        when(repository.findRunningJobExecutions("deletedMessagesJob")).thenReturn(Set.of(stale, busy, neverUpdated));
        var completed = execution(BatchStatus.COMPLETED);
        when(operator.start(any(Job.class), any(JobParameters.class))).thenReturn(completed);

        assertThat(scheduler.run(messagesJob, LocalDate.of(2026, 12, 20)))
                .isEqualTo(CleanupScheduler.Outcome.COMPLETED);

        verify(operator).recover(stale);
        verify(operator).recover(neverUpdated);
        verify(operator, never()).recover(busy);
    }
}
