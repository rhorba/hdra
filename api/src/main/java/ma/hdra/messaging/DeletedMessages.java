package ma.hdra.messaging;

import java.time.Instant;
import java.util.List;

/**
 * Story 5.3, public API for the cleanup job: messages deleted for everyone (story 4.4) whose tombstone is old enough to
 * go. Only tombstones: a DELETE event has no {@code deletedAt} and is never returned or removed, because sync and
 * clients that were offline still need it. Removing a tombstone frees its {@code clientMsgId} for the dedupe index; a
 * client retrying that exact send more than the retention later would store it again (accepted, security doc §8).
 */
public interface DeletedMessages {

    /**
     * Up to {@code limit} ids (hex) of messages deleted before {@code cutoff}, oldest deletion first. Calls in a row
     * return the same ids until they are {@link #purge purged}.
     */
    List<String> findDeletedBefore(Instant cutoff, int limit);

    /**
     * Removes the messages among {@code ids} that are still tombstones deleted before {@code cutoff}; any other id is
     * left alone, so a wrong id can never remove a live message.
     *
     * @return how many were removed
     */
    long purge(List<String> ids, Instant cutoff);
}
