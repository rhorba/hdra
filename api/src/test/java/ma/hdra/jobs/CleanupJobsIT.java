package ma.hdra.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.mongodb.MongoWriteException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.jobs.adapter.batch.CleanupJobsTestAccess;
import ma.hdra.media.application.MediaKeys;
import ma.hdra.media.application.MediaStore;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.batch.core.job.Job;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Story 5.3: both cleanup jobs against real Mongo (replica set) and SeaweedFS, launched as the nightly trigger does.
 * Each test names its own night ({@code runDate}), so job instances never collide across tests. Store objects cannot
 * be back-dated, so "old" objects come from a run date in the future and "young" ones from a run date in the past.
 */
@SpringBootTest
@Import({TestcontainersConfiguration.class, CleanupJobsTestAccess.class})
class CleanupJobsIT {

    static final AtomicInteger NIGHT = new AtomicInteger();
    static final String IMAGE = "image/jpeg";

    @Autowired
    MongoTemplate mongo;

    @Autowired
    MediaStore store;

    @Autowired
    CleanupJobsTestAccess jobs;

    @Autowired
    @Qualifier("deletedMessagesJob")
    Job deletedMessagesJob;

    @Autowired
    @Qualifier("orphanMediaJob")
    Job orphanMediaJob;

    /** A past night: cutoffs land well before now. */
    static LocalDate pastNight() {
        return LocalDate.of(2001, 1, 1).plusDays(NIGHT.incrementAndGet());
    }

    /** A future night: every object stored now is older than its 24 h cutoff. */
    static LocalDate futureNight() {
        return LocalDate.of(2100, 1, 1).plusDays(NIGHT.incrementAndGet());
    }

    static Instant midnight(LocalDate night) {
        return night.atStartOfDay(ZoneOffset.UTC).toInstant();
    }

    @Test
    void oldTombstonesGoWhileRecentTombstonesDeleteEventsAndLiveMessagesStay() {
        var night = pastNight();
        var oldTombstone = insert(tombstone(midnight(night).minus(Duration.ofDays(31))));
        var edgeTombstone = insert(tombstone(midnight(night).minus(Duration.ofDays(30))));
        var recentTombstone = insert(tombstone(midnight(night).minus(Duration.ofDays(5))));
        var deleteEvent = insert(message("DELETE").append("targetSeq", 1L));
        var live = insert(message("TEXT"));

        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");

        assertThat(exists(oldTombstone)).isFalse();
        // Exactly the retention old is not "before" the cutoff.
        assertThat(exists(edgeTombstone)).isTrue();
        assertThat(exists(recentTombstone)).isTrue();
        assertThat(exists(deleteEvent)).isTrue();
        assertThat(exists(live)).isTrue();
    }

    @Test
    void moreTombstonesThanOneChunkAreAllRemoved() {
        var night = pastNight();
        var ids = new java.util.ArrayList<ObjectId>();
        for (int i = 0; i < 1203; i++) {
            ids.add(insert(tombstone(midnight(night).minus(Duration.ofDays(40)))));
        }

        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");

        assertThat(mongo.getCollection("messages").countDocuments(new Document("_id", new Document("$in", ids))))
                .isZero();
    }

    @Test
    void aSecondStartTheSameNightIsSkipped() {
        var night = pastNight();
        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");

        var lateTombstone = insert(tombstone(midnight(night).minus(Duration.ofDays(40))));

        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("ALREADY_COMPLETE");
        assertThat(exists(lateTombstone)).isTrue();
    }

    @Test
    void unreferencedImagesAndLeftoverThumbnailsGoReferencedOnesAndForeignKeysStay() {
        var conversation = new ObjectId().toHexString();
        var kept = MediaKeys.keyOf(conversation, UUID.randomUUID());
        var unsent = MediaKeys.keyOf(conversation, UUID.randomUUID());
        var deletedImage = MediaKeys.keyOf(conversation, UUID.randomUUID());
        var foreign = "media/not-our-layout-" + UUID.randomUUID();
        for (var key : List.of(kept, MediaKeys.thumbKeyOf(kept), unsent, MediaKeys.thumbKeyOf(unsent), foreign)) {
            store.put(key, new byte[] {1}, IMAGE);
        }
        // The image went with its message (story 4.4) but its thumbnail was written afterwards.
        store.put(MediaKeys.thumbKeyOf(deletedImage), new byte[] {1}, IMAGE);
        insert(message("IMAGE").append("media", media(kept)));

        assertThat(jobs.run(orphanMediaJob, futureNight())).isEqualTo("COMPLETED");

        assertThat(store.head(kept)).isPresent();
        assertThat(store.head(MediaKeys.thumbKeyOf(kept))).isPresent();
        assertThat(store.head(foreign)).isPresent();
        assertThat(store.head(unsent)).isEmpty();
        assertThat(store.head(MediaKeys.thumbKeyOf(unsent))).isEmpty();
        assertThat(store.head(MediaKeys.thumbKeyOf(deletedImage))).isEmpty();
    }

    @Test
    void youngObjectsStayEvenWithoutAMessage() {
        var young = MediaKeys.keyOf(new ObjectId().toHexString(), UUID.randomUUID());
        store.put(young, new byte[] {1}, IMAGE);

        assertThat(jobs.run(orphanMediaJob, pastNight())).isEqualTo("COMPLETED");

        assertThat(store.head(young)).isPresent();
    }

    @Test
    void aRunLeftRunningByADeadPodIsRecoveredAndRestarted() {
        var night = pastNight();
        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");
        var tombstone = insert(tombstone(midnight(night).minus(Duration.ofDays(40))));
        // As a pod that died mid-run leaves it: execution and step still STARTED, last touched 6 h ago.
        var stale = Date.from(LocalDateTime.now()
                .minusHours(6)
                .atZone(java.time.ZoneId.systemDefault())
                .toInstant());
        var instanceId = jobs.lastInstanceId("deletedMessagesJob");
        mongo.getCollection("BATCH_JOB_EXECUTION")
                .updateMany(
                        new Document("jobInstanceId", instanceId),
                        new Document("$set", new Document("status", "STARTED").append("lastUpdated", stale)));
        mongo.getCollection("BATCH_STEP_EXECUTION")
                .updateMany(
                        new Document("jobExecutionId", jobs.lastExecutionId(instanceId)),
                        new Document("$set", new Document("status", "STARTED")));

        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");

        assertThat(exists(tombstone)).isFalse();
    }

    @Test
    void aRecentRunningExecutionIsLeftAloneAndTheStartIsSkipped() {
        var night = pastNight();
        assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("COMPLETED");
        var instanceId = jobs.lastInstanceId("deletedMessagesJob");
        mongo.getCollection("BATCH_JOB_EXECUTION")
                .updateMany(
                        new Document("jobInstanceId", instanceId),
                        new Document("$set", new Document("status", "STARTED")));
        try {
            assertThat(jobs.run(deletedMessagesJob, night)).isEqualTo("ALREADY_RUNNING");
        } finally {
            mongo.getCollection("BATCH_JOB_EXECUTION")
                    .updateMany(
                            new Document("jobInstanceId", instanceId),
                            new Document("$set", new Document("status", "COMPLETED")));
        }
    }

    @Test
    void theRepositoryRefusesASecondLiveExecutionOfOneInstance() {
        var instanceId = 9_000_000L + NIGHT.incrementAndGet();
        var executions = mongo.getCollection("BATCH_JOB_EXECUTION");
        executions.insertOne(new Document("jobExecutionId", instanceId)
                .append("jobInstanceId", instanceId)
                .append("status", "STARTED"));
        executions.insertOne(new Document("jobExecutionId", instanceId + 1)
                .append("jobInstanceId", instanceId)
                .append("status", "FAILED"));

        assertThatThrownBy(() -> executions.insertOne(new Document("jobExecutionId", instanceId + 2)
                        .append("jobInstanceId", instanceId)
                        .append("status", "STARTING")))
                .isInstanceOf(MongoWriteException.class);
        executions.deleteMany(new Document("jobInstanceId", instanceId));
    }

    Document tombstone(Instant deletedAt) {
        return message("TEXT").append("deletedAt", Date.from(deletedAt));
    }

    Document message(String type) {
        return new Document("conversationId", new ObjectId())
                .append("seq", 1L)
                .append("senderId", "jobs-it")
                .append("clientMsgId", UUID.randomUUID().toString())
                .append("type", type)
                .append("createdAt", new Date());
    }

    static Document media(String key) {
        return new Document("key", key)
                .append("mime", IMAGE)
                .append("size", 1L)
                .append("w", 1)
                .append("h", 1)
                .append("status", "READY");
    }

    ObjectId insert(Document doc) {
        mongo.getCollection("messages").insertOne(doc);
        return doc.getObjectId("_id");
    }

    boolean exists(ObjectId id) {
        return mongo.getCollection("messages").countDocuments(new Document("_id", id)) == 1;
    }
}
