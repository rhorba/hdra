package ma.hdra.jobs.adapter.batch;

import java.time.LocalDate;
import org.bson.Document;
import org.springframework.batch.core.job.Job;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Lets CleanupJobsIT drive the package-private scheduler and read the job repository. */
@TestComponent
public class CleanupJobsTestAccess {

    private final CleanupScheduler scheduler;
    private final MongoTemplate mongo;

    CleanupJobsTestAccess(CleanupScheduler scheduler, MongoTemplate mongo) {
        this.scheduler = scheduler;
        this.mongo = mongo;
    }

    public String run(Job job, LocalDate night) {
        return scheduler.run(job, night).name();
    }

    public long lastInstanceId(String jobName) {
        return mongo.getCollection("BATCH_JOB_INSTANCE")
                .find(new Document("jobName", jobName))
                .sort(new Document("jobInstanceId", -1))
                .first()
                .get("jobInstanceId", Number.class)
                .longValue();
    }

    public long lastExecutionId(long instanceId) {
        return mongo.getCollection("BATCH_JOB_EXECUTION")
                .find(new Document("jobInstanceId", instanceId))
                .sort(new Document("jobExecutionId", -1))
                .first()
                .get("jobExecutionId", Number.class)
                .longValue();
    }
}
