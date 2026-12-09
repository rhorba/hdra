package ma.hdra.users.adapter.mongo;

import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import ma.hdra.shared.migration.Migration;
import ma.hdra.shared.migration.MongoSchema;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/**
 * Database doc §2, story 3.0: {@code users} is keyed by the token subject; {@code nameLower} serves the anchored
 * prefix search. Limits match {@code UserDirectoryService} (lower-casing can lengthen a name, hence the looser cap).
 */
@Component
class M007UsersCollection implements Migration {

    static final String SCHEMA = """
            {
              bsonType: "object",
              required: ["_id", "name", "nameLower", "createdAt", "updatedAt"],
              properties: {
                _id: { bsonType: "string", minLength: 1 },
                name: { bsonType: "string", minLength: 1, maxLength: 100 },
                nameLower: { bsonType: "string", minLength: 1, maxLength: 300 },
                email: { bsonType: "string", maxLength: 320 },
                createdAt: { bsonType: "date" },
                updatedAt: { bsonType: "date" }
              }
            }
            """;

    @Override
    public String id() {
        return "007-users-collection";
    }

    @Override
    public void apply(MongoTemplate mongo) {
        MongoSchema.ensureValidator(mongo, "users", Document.parse(SCHEMA));
        mongo.getCollection("users")
                .createIndex(Indexes.ascending("nameLower", "_id"), new IndexOptions().name("nameLower_id"));
    }
}
