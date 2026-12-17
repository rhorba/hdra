package ma.hdra.shared.flags;

import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Story 5.1, system design §2: {@code featureFlags} is keyed by the flag's name. Names are lower-case slugs so they
 * read the same in config, logs and the client; the allow-list is capped so a flag document stays small.
 *
 * <p>{@code percent} must be a BSON int: in mongosh write {@code percent: NumberInt(30)}, since a bare {@code 30} is a
 * double and the validator rejects it.
 */
@Component
class M011FeatureFlagsCollection implements Migration {

    static final String COLLECTION = "featureFlags";

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["_id", "enabled", "percent", "allowUsers", "updatedAt"],
              properties: {
                _id: { bsonType: "string", minLength: 1, maxLength: 64, pattern: "^[a-z0-9][a-z0-9.-]*$" },
                enabled: { bsonType: "bool" },
                percent: { bsonType: "int", minimum: 0, maximum: 100 },
                allowUsers: { bsonType: "array", maxItems: 1000, items: { bsonType: "string" } },
                updatedAt: { bsonType: "date" }
              }
            }
            """;

    @Override
    public String id() {
        return "011-feature-flags-collection";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, COLLECTION, Document.parse(SCHEMA));
    }
}
