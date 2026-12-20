package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.Filters;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import ma.hdra.shared.migration.Migration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 5.3: the orphan media sweep asks, per store key, whether a message still points at it. Only IMAGE messages
 * that kept their media are indexed. Not unique: nothing stops two sends naming one uploaded object.
 */
@Component
class M014MediaKeyIndex implements Migration {

    @Override
    public String id() {
        return "014-messages-media-key-index";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        mongo.getCollection("messages")
                .createIndex(
                        Indexes.ascending("media.key"),
                        new IndexOptions()
                                .partialFilterExpression(Filters.exists("media.key"))
                                .name("media.key_partial"));
    }
}
