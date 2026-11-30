package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import ma.hdra.shared.migration.Migration;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Database doc §2 index table (messages + conversations). createIndex is a no-op when the same index exists. */
@Component
class M003MessagingIndexes implements Migration {

    @Override
    public String id() {
        return "003-messaging-indexes";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        var messages = mongo.getCollection("messages");
        // History pages, sync range reads, and no two messages with one seq in a conversation.
        messages.createIndex(
                Indexes.compoundIndex(Indexes.ascending("conversationId"), Indexes.descending("seq")),
                new IndexOptions().unique(true).name("conversationId_seq_unique"));
        // Dedupe of client retries (system design §Dedupe).
        messages.createIndex(
                Indexes.ascending("conversationId", "senderId", "clientMsgId"),
                new IndexOptions().unique(true).name("conversationId_senderId_clientMsgId_unique"));
        // Cleanup job: only soft-deleted messages are indexed.
        messages.createIndex(
                Indexes.ascending("deletedAt"),
                new IndexOptions()
                        .partialFilterExpression(new Document("deletedAt", new Document("$exists", true)))
                        .name("deletedAt_partial"));

        var conversations = mongo.getCollection("conversations");
        // Conversation list and sync for one user, most recent first.
        conversations.createIndex(
                Indexes.compoundIndex(Indexes.ascending("members.userId"), Indexes.descending("updatedAt")),
                new IndexOptions().name("members.userId_updatedAt"));
        // One DIRECT conversation per pair; groups have no directKey (sparse).
        conversations.createIndex(
                Indexes.ascending("directKey"),
                new IndexOptions().unique(true).sparse(true).name("directKey_unique_sparse"));
    }
}
