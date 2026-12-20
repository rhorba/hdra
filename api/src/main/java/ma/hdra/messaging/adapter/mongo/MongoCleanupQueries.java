package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import ma.hdra.messaging.DeletedMessages;
import ma.hdra.messaging.MediaReferences;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/**
 * Story 5.3: the cleanup job's reads and its one delete. Each filter is served by an index: {@code deletedAt_partial}
 * (M003) and {@code media.key_partial} (M014).
 */
@Repository
class MongoCleanupQueries implements DeletedMessages, MediaReferences {

    static final int MAX_KEYS = 1000;

    private final MongoTemplate mongo;

    MongoCleanupQueries(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public List<String> findDeletedBefore(Instant cutoff, int limit) {
        var ids = new ArrayList<String>(limit);
        mongo.getCollection("messages")
                .find(Filters.lt("deletedAt", Date.from(cutoff)))
                .sort(Sorts.ascending("deletedAt"))
                .projection(Projections.include("_id"))
                .limit(limit)
                .forEach(d -> ids.add(d.getObjectId("_id").toHexString()));
        return ids;
    }

    @Override
    public long purge(List<String> ids, Instant cutoff) {
        if (ids.isEmpty()) {
            return 0;
        }
        var objectIds =
                ids.stream().filter(ObjectId::isValid).map(ObjectId::new).toList();
        return mongo.getCollection("messages")
                .deleteMany(Filters.and(Filters.in("_id", objectIds), Filters.lt("deletedAt", Date.from(cutoff))))
                .getDeletedCount();
    }

    @Override
    public Set<String> referenced(Collection<String> keys) {
        if (keys.size() > MAX_KEYS) {
            throw new IllegalArgumentException("At most " + MAX_KEYS + " keys per call");
        }
        var found = new HashSet<String>();
        if (keys.isEmpty()) {
            return found;
        }
        mongo.getCollection("messages")
                .find(Filters.in("media.key", keys))
                .projection(Projections.fields(Projections.include("media.key"), Projections.excludeId()))
                .forEach(d -> found.add(d.get("media", Document.class).getString("key")));
        return found;
    }
}
