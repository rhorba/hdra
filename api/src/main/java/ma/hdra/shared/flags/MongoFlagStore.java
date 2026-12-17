package ma.hdra.shared.flags;

import java.util.Date;
import java.util.HashSet;
import java.util.List;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

/** Reads the {@code featureFlags} collection that {@link M011FeatureFlagsCollection} creates. */
class MongoFlagStore implements FlagStore {

    private final MongoTemplate mongo;

    MongoFlagStore(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public List<FeatureFlag> findAll() {
        return mongo.find(new Query(), Document.class, M011FeatureFlagsCollection.COLLECTION).stream()
                .map(MongoFlagStore::toFlag)
                .toList();
    }

    private static FeatureFlag toFlag(Document d) {
        Date updatedAt = d.getDate("updatedAt");
        return new FeatureFlag(
                d.getString("_id"),
                d.getBoolean("enabled", false),
                d.getInteger("percent", 0),
                new HashSet<>(d.getList("allowUsers", String.class, List.of())),
                updatedAt == null ? null : updatedAt.toInstant());
    }
}
