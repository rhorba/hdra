package ma.hdra.shared.migration;

import org.springframework.data.mongodb.core.MongoTemplate;

/**
 * One schema change (validator, index, data fix), applied once per database. Declare it as a Spring bean in the module
 * that owns the collection.
 *
 * <p>Rules: the id is permanent and sorts into run order ({@code "001-conversations-validator"}); a migration that
 * shipped is never edited, only followed by a new one; {@link #apply} should be idempotent where it can, because a
 * crash after it ran but before it was recorded runs it again.
 */
public interface Migration {

    String id();

    void apply(MongoTemplate mongo);
}
