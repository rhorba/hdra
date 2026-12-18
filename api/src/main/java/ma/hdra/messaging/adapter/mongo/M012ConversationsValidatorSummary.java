package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 5.2: M006's schema plus an optional boolean {@code summaryEnabled}, the group's AI-summary opt-in. Optional, so
 * every conversation from before it stays valid; the application reads absent as false. M006 shipped, so it is
 * replaced by this full copy rather than edited.
 */
@Component
class M012ConversationsValidatorSummary implements Migration {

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
                    required: ["userId", "joinedSeq"],
                    properties: {
                      userId: { bsonType: "string" },
                      joinedSeq: { bsonType: ["long", "int"], minimum: 0 }
                    }
                  }
                },
                lastSeq: { bsonType: ["long", "int"], minimum: 0 },
                directKey: { bsonType: "string" },
                summaryEnabled: { bsonType: "bool" }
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
        return "012-conversations-validator-summary";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "conversations", Document.parse(SCHEMA));
    }
}
