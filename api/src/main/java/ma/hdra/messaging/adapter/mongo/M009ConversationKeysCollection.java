package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 4.2: {@code conversationKeys} holds each conversation's data keys, wrapped under a master key (database doc
 * §3.4). Version starts at 2: key version 1 is the master key itself. One key per {conversationId, version}; the
 * {@code kekId} index finds the keys a master key rotation still has to re-wrap.
 */
@Component
class M009ConversationKeysCollection implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["conversationId", "version", "wrappedDataKey", "kekId", "createdAt"],
              properties: {
                conversationId: { bsonType: "objectId" },
                version: { bsonType: ["int", "long"], minimum: 2 },
                wrappedDataKey: { bsonType: "binData" },
                kekId: { bsonType: "string" },
                createdAt: { bsonType: "date" }
              }
            }
            """;

    @Override
    public String id() {
        return "009-conversation-keys-collection";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "conversationKeys", Document.parse(SCHEMA));
        var keys = mongo.getCollection("conversationKeys");
        keys.createIndex(
                Indexes.ascending("conversationId", "version"),
                new IndexOptions().unique(true).name("conversationId_version_unique"));
        keys.createIndex(Indexes.ascending("kekId"), new IndexOptions().name("kekId"));
    }
}
