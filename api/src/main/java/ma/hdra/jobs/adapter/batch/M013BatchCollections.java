package ma.hdra.jobs.adapter.batch;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import java.util.List;
import ma.hdra.shared.migration.Migration;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 5.3, ADR-7: Spring Batch 6's MongoDB job repository, as its {@code schema-mongodb.js}, with two indexes made
 * unique so the repository itself is the lock between pods: two pods starting the same night's job cannot both create
 * its instance ({@code jobName + jobKey}), nor both start an execution of it while one is running (one live execution
 * per instance). The loser gets a duplicate key error and skips that run.
 */
@Component
class M013BatchCollections implements Migration {

    static final List<String> COLLECTIONS =
            List.of("BATCH_JOB_INSTANCE", "BATCH_JOB_EXECUTION", "BATCH_STEP_EXECUTION", "BATCH_SEQUENCES");

    static final List<String> SEQUENCES =
            List.of("BATCH_JOB_INSTANCE_SEQ", "BATCH_JOB_EXECUTION_SEQ", "BATCH_STEP_EXECUTION_SEQ");

    /** BatchStatus values of an execution that is (or claims to be) running. */
    static final List<String> LIVE = List.of("STARTING", "STARTED", "STOPPING");

    @Override
    public String id() {
        return "013-batch-collections";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        for (var name : COLLECTIONS) {
            if (!mongo.collectionExists(name)) {
                mongo.createCollection(name);
            }
        }
        var sequences = mongo.getCollection("BATCH_SEQUENCES");
        for (var id : SEQUENCES) {
            try {
                sequences.insertOne(new Document("_id", id).append("count", 0L));
            } catch (MongoWriteException e) {
                // A rerun after a crash: the counter is already there and may have moved on.
                if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                    throw e;
                }
            }
        }

        var instances = mongo.getCollection("BATCH_JOB_INSTANCE");
        instances.createIndex(Indexes.ascending("jobName"), new IndexOptions().name("job_name_idx"));
        instances.createIndex(
                Indexes.ascending("jobName", "jobKey"),
                new IndexOptions().unique(true).name("job_name_key_unique"));
        instances.createIndex(Indexes.descending("jobInstanceId"), new IndexOptions().name("job_instance_idx"));

        var executions = mongo.getCollection("BATCH_JOB_EXECUTION");
        executions.createIndex(Indexes.ascending("jobInstanceId"), new IndexOptions().name("job_instance_idx"));
        executions.createIndex(
                Indexes.ascending("jobInstanceId", "status"), new IndexOptions().name("job_instance_status_idx"));
        executions.createIndex(
                Indexes.ascending("jobInstanceId"),
                new IndexOptions()
                        .unique(true)
                        .partialFilterExpression(Filters.in("status", LIVE))
                        .name("job_instance_live_unique"));

        mongo.getCollection("BATCH_STEP_EXECUTION")
                .createIndex(Indexes.ascending("stepExecutionId"), new IndexOptions().name("step_execution_idx"));
    }
}
