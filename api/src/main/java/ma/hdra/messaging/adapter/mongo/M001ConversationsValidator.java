package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Database doc §2: {@code type} is DIRECT or GROUP; 2–256 members; a DIRECT conversation has exactly two members and a
 * {@code directKey} (the sorted pair, unique via M003). Applies to updates too, so a third member can never be pushed.
 */
@Component
class M001ConversationsValidator implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["type", "members"],
              properties: {
                type: { enum: ["DIRECT", "GROUP"] },
                members: {
                  bsonType: "array",
                  minItems: 2,
                  maxItems: 256,
                  items: {
                    bsonType: "object",
                    required: ["userId"],
                    properties: { userId: { bsonType: "string" } }
                  }
                },
                lastSeq: { bsonType: ["long", "int"], minimum: 0 },
                directKey: { bsonType: "string" }
              },
              anyOf: [
                { properties: { type: { enum: ["GROUP"] } } },
                {
                  required: ["directKey"],
                  properties: { type: { enum: ["DIRECT"] }, members: { minItems: 2, maxItems: 2 } }
                }
              ]
            }
            """;

    @Override
    public String id() {
        return "001-conversations-validator";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "conversations", Document.parse(SCHEMA));
    }
}
