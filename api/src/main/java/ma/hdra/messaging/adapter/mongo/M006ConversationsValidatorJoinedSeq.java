package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * M001's schema plus a typed {@code members[].joinedSeq} (long ≥ 0, database doc §2). Typed, not required: absent
 * reads as 0, and a node still on older code during a rolling deploy must keep adding members. M001 shipped, so it is
 * replaced by this full copy rather than edited.
 */
@Component
class M006ConversationsValidatorJoinedSeq implements Migration {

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
                    properties: {
                      userId: { bsonType: "string" },
                      joinedSeq: { bsonType: ["long", "int"], minimum: 0 }
                    }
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
        return "006-conversations-validator-joined-seq";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "conversations", Document.parse(SCHEMA));
    }
}
