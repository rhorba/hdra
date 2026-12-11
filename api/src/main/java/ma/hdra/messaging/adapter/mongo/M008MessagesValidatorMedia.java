package ma.hdra.messaging.adapter.mongo;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 4.1: M002's schema plus an optional {@code media} object for IMAGE messages (system design §collections). Inside
 * it, everything but {@code thumbKey} is required, so no writer can store an image without the type and size the store
 * reported. Optional at the top level: TEXT messages, and every message stored before this, have none. M002 shipped, so
 * it is replaced by this full copy rather than edited.
 */
@Component
class M008MessagesValidatorMedia implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["conversationId", "seq", "senderId", "clientMsgId", "type", "createdAt"],
              properties: {
                seq: { bsonType: ["long", "int"], minimum: 1 },
                senderId: { bsonType: "string" },
                clientMsgId: { bsonType: "string" },
                type: { enum: ["TEXT", "IMAGE", "SYSTEM"] },
                createdAt: { bsonType: "date" },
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
        return "008-messages-validator-media";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "messages", Document.parse(SCHEMA));
    }
}
