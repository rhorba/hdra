package ma.hdra.messaging.adapter.mongo;

import static ma.hdra.messaging.adapter.mongo.MongoMessageRepository.DURABLE;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Sorts;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.application.ConversationKeyStore;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/**
 * Story 4.2. Writes are majority-durable and reads majority-committed: a data key that could still roll back must never
 * seal a body, or that body would be lost with it.
 */
@Repository
class MongoConversationKeyStore implements ConversationKeyStore {

    private final MongoTemplate mongo;

    MongoConversationKeyStore(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    private MongoCollection<Document> keys() {
        return mongo.getCollection("conversationKeys")
                .withReadConcern(ReadConcern.MAJORITY)
                .withWriteConcern(DURABLE);
    }

    @Override
    public Optional<WrappedDataKey> find(String conversationId, int version) {
        // Served by the unique {conversationId, version} index (M009).
        var doc = keys().find(new Document("conversationId", new ObjectId(conversationId)).append("version", version))
                .first();
        return Optional.ofNullable(doc).map(MongoConversationKeyStore::toKey);
    }

    @Override
    public Optional<WrappedDataKey> latest(String conversationId) {
        // The same index, walked backwards.
        var doc = keys().find(new Document("conversationId", new ObjectId(conversationId)))
                .sort(Sorts.descending("version"))
                .first();
        return Optional.ofNullable(doc).map(MongoConversationKeyStore::toKey);
    }

    @Override
    public boolean insert(WrappedDataKey key) {
        var doc = new Document("conversationId", new ObjectId(key.conversationId()))
                .append("version", key.version())
                .append("wrappedDataKey", new Binary(key.wrapped()))
                .append("kekId", key.kekId())
                .append("createdAt", Date.from(key.createdAt()));
        try {
            keys().insertOne(doc);
            return true;
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
            return false;
        }
    }

    @Override
    public List<WrappedDataKey> wrappedBy(String kekId, int limit) {
        // Served by the {kekId} index (M009).
        var found = new ArrayList<WrappedDataKey>(limit);
        keys().find(new Document("kekId", kekId)).limit(limit).forEach(d -> found.add(toKey(d)));
        return found;
    }

    @Override
    public boolean rewrap(
            String conversationId, int version, String expectedKekId, byte[] newWrapped, String newKekId) {
        var filter = new Document("conversationId", new ObjectId(conversationId))
                .append("version", version)
                .append("kekId", expectedKekId);
        var set = new Document("wrappedDataKey", new Binary(newWrapped)).append("kekId", newKekId);
        return keys().updateOne(filter, new Document("$set", set)).getMatchedCount() == 1;
    }

    private static WrappedDataKey toKey(Document d) {
        return new WrappedDataKey(
                d.getObjectId("conversationId").toHexString(),
                d.get("version", Number.class).intValue(),
                d.get("wrappedDataKey", Binary.class).getData(),
                d.getString("kekId"),
                d.getDate("createdAt").toInstant());
    }
}
