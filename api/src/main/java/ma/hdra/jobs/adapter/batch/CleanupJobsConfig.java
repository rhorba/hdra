package ma.hdra.jobs.adapter.batch;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import ma.hdra.media.MediaInventory;
import ma.hdra.media.MediaInventory.StoredMedia;
import ma.hdra.messaging.DeletedMessages;
import ma.hdra.messaging.MediaReferences;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoTransactionManager;

/**
 * Story 5.3: the two cleanup jobs, one chunk step each. Readers and writers are step-scoped, so each run gets fresh
 * ones built from its {@code runDate}. Removed items are also counted in {@code hdra.jobs.removed} (tag {@code job});
 * Batch's own observations ({@code spring.batch.job}, {@code spring.batch.step}) time each run.
 */
@Configuration(proxyBeanMethods = false)
class CleanupJobsConfig {

    static final String DELETED_MESSAGES = "deletedMessagesJob";
    static final String ORPHAN_MEDIA = "orphanMediaJob";

    @Bean
    Job deletedMessagesJob(JobRepository repository, Step purgeDeletedMessages) {
        return new JobBuilder(DELETED_MESSAGES, repository)
                .start(purgeDeletedMessages)
                .build();
    }

    @Bean
    Step purgeDeletedMessages(
            JobRepository repository,
            MongoTransactionManager batchTransactionManager,
            JobsProperties properties,
            DeletedMessagesReader deletedMessagesReader,
            DeletedMessagesWriter deletedMessagesWriter) {
        return new StepBuilder("purgeDeletedMessages", repository)
                .<String, String>chunk(properties.chunkSize())
                .transactionManager(batchTransactionManager)
                .reader(deletedMessagesReader)
                .writer(deletedMessagesWriter)
                .build();
    }

    @Bean
    @StepScope
    DeletedMessagesReader deletedMessagesReader(
            DeletedMessages messages,
            JobsProperties properties,
            @Value("#{jobParameters['" + RunDate.PARAMETER + "']}") String runDate) {
        return new DeletedMessagesReader(
                messages,
                RunDate.cutoff(runDate, properties.zone(), properties.deletedRetention()),
                properties.chunkSize());
    }

    @Bean
    @StepScope
    DeletedMessagesWriter deletedMessagesWriter(
            DeletedMessages messages,
            JobsProperties properties,
            MeterRegistry meters,
            @Value("#{jobParameters['" + RunDate.PARAMETER + "']}") String runDate) {
        return new DeletedMessagesWriter(
                messages,
                RunDate.cutoff(runDate, properties.zone(), properties.deletedRetention()),
                removed(meters, DELETED_MESSAGES));
    }

    @Bean
    Job orphanMediaJob(JobRepository repository, Step sweepOrphanMedia) {
        return new JobBuilder(ORPHAN_MEDIA, repository).start(sweepOrphanMedia).build();
    }

    @Bean
    Step sweepOrphanMedia(
            JobRepository repository,
            MongoTransactionManager batchTransactionManager,
            JobsProperties properties,
            OrphanMediaReader orphanMediaReader,
            OrphanMediaProcessor orphanMediaProcessor,
            OrphanMediaWriter orphanMediaWriter) {
        return new StepBuilder("sweepOrphanMedia", repository)
                .<StoredMedia, StoredMedia>chunk(properties.chunkSize())
                .transactionManager(batchTransactionManager)
                .reader(orphanMediaReader)
                .processor(orphanMediaProcessor)
                .writer(orphanMediaWriter)
                .build();
    }

    @Bean
    @StepScope
    OrphanMediaReader orphanMediaReader(MediaInventory inventory, JobsProperties properties) {
        return new OrphanMediaReader(inventory, properties.chunkSize());
    }

    @Bean
    @StepScope
    OrphanMediaProcessor orphanMediaProcessor(
            JobsProperties properties, @Value("#{jobParameters['" + RunDate.PARAMETER + "']}") String runDate) {
        return new OrphanMediaProcessor(RunDate.cutoff(runDate, properties.zone(), properties.orphanAge()));
    }

    @Bean
    @StepScope
    OrphanMediaWriter orphanMediaWriter(MediaReferences references, MediaInventory inventory, MeterRegistry meters) {
        return new OrphanMediaWriter(references, inventory, removed(meters, ORPHAN_MEDIA));
    }

    private static Counter removed(MeterRegistry meters, String job) {
        return Counter.builder("hdra.jobs.removed")
                .description("Items removed by a cleanup job")
                .tag("job", job)
                .register(meters);
    }
}
