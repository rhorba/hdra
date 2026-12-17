package ma.hdra.shared.flags;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.ReplaceOptions;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.TreeSet;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

/** Reads and writes the {@code featureFlags} collection that {@link M011FeatureFlagsCollection} creates. */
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

    /** {@code percent} goes in as a BSON int, as M011's validator requires; the allow-list is stored sorted. */
    @Override
    public void save(FeatureFlag flag) {
        var doc = new Document("_id", flag.name())
                .append("enabled", flag.enabled())
                .append("percent", Integer.valueOf(flag.percent()))
                .append("allowUsers", List.copyOf(new TreeSet<>(flag.allowUsers())))
                .append("updatedAt", Date.from(flag.updatedAt()));
        mongo.getCollection(M011FeatureFlagsCollection.COLLECTION)
                .replaceOne(Filters.eq("_id", flag.name()), doc, new ReplaceOptions().upsert(true));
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
