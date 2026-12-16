package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 4.4: M008's schema plus the DELETE type, its {@code targetSeq} (the seq of the message it deletes, ≥ 1), and a
 * tombstone's {@code deletedAt}. Both are optional at the top level: only DELETE events have a target, only deleted
 * messages a deletion time. M008 shipped, so it is replaced by this full copy rather than edited.
 */
@Component
class M010MessagesValidatorDelete implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["conversationId", "seq", "senderId", "clientMsgId", "type", "createdAt"],
              properties: {
                seq: { bsonType: ["long", "int"], minimum: 1 },
                senderId: { bsonType: "string" },
                clientMsgId: { bsonType: "string" },
                type: { enum: ["TEXT", "IMAGE", "SYSTEM", "DELETE"] },
                createdAt: { bsonType: "date" },
                targetSeq: { bsonType: ["long", "int"], minimum: 1 },
                deletedAt: { bsonType: "date" },
                media: {
                  bsonType: "object",
                  required: ["key", "mime", "size", "w", "h", "status"],
                  properties: {
                    key: { bsonType: "string" },
                    mime: { enum: ["image/jpeg", "image/png", "image/webp"] },
                    size: { bsonType: ["long", "int"], minimum: 1 },
                    w: { bsonType: "int", minimum: 1 },
                    h: { bsonType: "int", minimum: 1 },
                    thumbKey: { bsonType: "string" },
                    status: { enum: ["PENDING", "READY", "FAILED"] }
                  }
                }
              }
            }
            """;

    @Override
    public String id() {
        return "010-messages-validator-delete";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "messages", Document.parse(SCHEMA));
    }
}
