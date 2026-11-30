package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Database doc §2: the fields every message needs; {@code seq} ≥ 1 (assigned by {@code $inc}, rule §3.1). */
@Component
class M002MessagesValidator implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["conversationId", "seq", "senderId", "clientMsgId", "type", "createdAt"],
              properties: {
                seq: { bsonType: ["long", "int"], minimum: 1 },
                senderId: { bsonType: "string" },
                clientMsgId: { bsonType: "string" },
                type: { enum: ["TEXT", "IMAGE", "SYSTEM"] },
                createdAt: { bsonType: "date" }
              }
            }
            """;

    @Override
    public String id() {
        return "002-messages-validator";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "messages", Document.parse(SCHEMA));
    }
}
