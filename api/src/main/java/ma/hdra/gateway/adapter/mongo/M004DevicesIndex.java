package ma.hdra.gateway.adapter.mongo;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import ma.hdra.shared.migration.Migration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Database doc §2: a user's devices, the fan-out lookup fallback when Redis routing is missing. */
@Component
class M004DevicesIndex implements Migration {

    @Override
    public String id() {
        return "004-devices-user-index";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        mongo.getCollection("devices").createIndex(Indexes.ascending("userId"), new IndexOptions().name("userId"));
    }
}
