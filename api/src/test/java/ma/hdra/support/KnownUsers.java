package ma.hdra.support;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import java.util.Collection;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * Story 3.0: conversations only gain users who have signed in. Tests that put made-up ids in conversations sign
 * them in here first (the name is the id), as the REST filter or the WebSocket auth would.
 */
public final class KnownUsers {

    private KnownUsers() {}

    public static void register(MongoTemplate mongo, String... ids) {
        register(mongo, List.of(ids));
    }

    public static void register(MongoTemplate mongo, Collection<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        var now = new Date();
        var writes = ids.stream()
                .distinct()
                .map(id -> new UpdateOneModel<org.bson.Document>(
                        Filters.eq("_id", id),
                        Updates.combine(
                                Updates.set("name", id),
                                Updates.set("nameLower", id.toLowerCase(Locale.ROOT)),
                                Updates.set("updatedAt", now),
                                Updates.setOnInsert("createdAt", now)),
                        new UpdateOptions().upsert(true)))
                .toList();
        mongo.getCollection("users").bulkWrite(writes);
    }
}
