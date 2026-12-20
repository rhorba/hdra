package ma.hdra.jobs.adapter.batch;

import java.time.Instant;
import ma.hdra.media.MediaInventory.StoredMedia;
import org.springframework.batch.infrastructure.item.ItemProcessor;

/**
 * Story 5.3: only objects older than the cutoff and inside the media layout go on to the writer; the rest are filtered
 * (Batch counts them as {@code filterCount}). Young objects may belong to a send still on its way.
 */
class OrphanMediaProcessor implements ItemProcessor<StoredMedia, StoredMedia> {

    private final Instant cutoff;

    OrphanMediaProcessor(Instant cutoff) {
        this.cutoff = cutoff;
    }

    @Override
    public StoredMedia process(StoredMedia item) {
        if (item.imageKey().isEmpty() || !item.lastModified().isBefore(cutoff)) {
            return null;
        }
        return item;
    }
}
