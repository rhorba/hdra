package ma.hdra.shared.migration;

import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Idempotent helpers for {@link Migration}s. */
public final class MongoSchema {

    private MongoSchema() {}

    /**
     * Creates the collection with this {@code $jsonSchema} validator, or replaces the validator if the collection
     * exists. Strict + error: inserts and updates that break the schema fail (database doc §2).
     */
    public static void ensureValidator(MongoTemplate mongo, String collection, Document jsonSchema) {
        var validator = new Document("$jsonSchema", jsonSchema);
        if (mongo.collectionExists(collection)) {
            mongo.executeCommand(new Document("collMod", collection)
                    .append("validator", validator)
                    .append("validationLevel", "strict")
                    .append("validationAction", "error"));
        } else {
            mongo.executeCommand(new Document("create", collection)
                    .append("validator", validator)
                    .append("validationLevel", "strict")
                    .append("validationAction", "error"));
        }
    }
}
