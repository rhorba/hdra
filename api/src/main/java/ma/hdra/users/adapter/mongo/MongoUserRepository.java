package ma.hdra.users.adapter.mongo;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.util.Collection;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import ma.hdra.users.application.UserRepository;
import ma.hdra.users.domain.UserSummary;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

@Repository
class MongoUserRepository implements UserRepository {

    private static final String COLLECTION = "users";

    private final MongoTemplate mongo;

    MongoUserRepository(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void upsert(String id, String name, String nameLower, String email, Instant now) {
        var at = Date.from(now);
        var update = Updates.combine(
                Updates.set("name", name),
                Updates.set("nameLower", nameLower),
                email == null ? Updates.unset("email") : Updates.set("email", email),
                Updates.set("updatedAt", at),
                Updates.setOnInsert("createdAt", at));
        mongo.getCollection(COLLECTION).updateOne(Filters.eq("_id", id), update, new UpdateOptions().upsert(true));
    }

    @Override
    public Set<String> existing(Collection<String> ids) {
        var found = new HashSet<String>();
        mongo.getCollection(COLLECTION)
                .find(Filters.in("_id", ids))
                .projection(Projections.include("_id"))
                .forEach(d -> found.add(d.getString("_id")));
        return found;
    }

    @Override
    public Map<String, String> namesOf(Collection<String> ids) {
        var names = new HashMap<String, String>();
        mongo.getCollection(COLLECTION)
                .find(Filters.in("_id", ids))
                .projection(Projections.include("name"))
                .forEach(d -> names.put(d.getString("_id"), d.getString("name")));
        return names;
    }

    /**
     * Anchored and quoted, so the query text is never a pattern and the {@code nameLower_id} index bounds the scan
     * to the prefix.
     */
    @Override
    public List<UserSummary> searchByNamePrefix(String prefixLower, String excludeId, int limit) {
        return mongo.getCollection(COLLECTION)
                .find(Filters.and(
                        Filters.regex("nameLower", "^" + Pattern.quote(prefixLower)), Filters.ne("_id", excludeId)))
                .projection(Projections.include("name"))
                .sort(Sorts.ascending("nameLower", "_id"))
                .limit(limit)
                .map((Document d) -> new UserSummary(d.getString("_id"), d.getString("name")))
                .into(new java.util.ArrayList<>());
    }
}
