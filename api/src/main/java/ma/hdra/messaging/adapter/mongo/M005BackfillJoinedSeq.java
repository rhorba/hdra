package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.UpdateOptions;
import java.util.List;
import ma.hdra.shared.migration.Migration;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 1.5, database doc §2: members stored before {@code joinedSeq} existed get 0, so they keep seeing the whole
 * history. Only members without the field are touched, so a rerun changes nothing.
 */
@Component
class M005BackfillJoinedSeq implements Migration {

    private static final Document MISSING = new Document("$exists", false);

    @Override
    public String id() {
        return "005-backfill-member-joined-seq";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        mongo.getCollection("conversations")
                .updateMany(
                        new Document("members", new Document("$elemMatch", new Document("joinedSeq", MISSING))),
                        new Document("$set", new Document("members.$[m].joinedSeq", 0L)),
                        new UpdateOptions().arrayFilters(List.of(new Document("m.joinedSeq", MISSING))));
    }
}
