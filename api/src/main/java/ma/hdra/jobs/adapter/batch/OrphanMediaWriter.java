package ma.hdra.jobs.adapter.batch;

import io.micrometer.core.instrument.Counter;
import java.util.Optional;
import ma.hdra.media.MediaInventory;
import ma.hdra.media.MediaInventory.StoredMedia;
import ma.hdra.messaging.MediaReferences;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

/**
 * Story 5.3: one lookup per chunk for the image keys its objects belong to, then one bulk delete of every object whose
 * image no message points at: an unsent upload, the image of a message deleted for everyone that the delete failed to
 * remove, and a thumbnail written after its image went (security doc §8).
 */
class OrphanMediaWriter implements ItemWriter<StoredMedia> {

    private final MediaReferences references;
    private final MediaInventory inventory;
    private final Counter removed;

    OrphanMediaWriter(MediaReferences references, MediaInventory inventory, Counter removed) {
        this.references = references;
        this.inventory = inventory;
        this.removed = removed;
    }

    @Override
    public void write(Chunk<? extends StoredMedia> chunk) {
        var imageKeys = chunk.getItems().stream()
                .map(StoredMedia::imageKey)
                .flatMap(Optional::stream)
                .distinct()
                .toList();
        var kept = references.referenced(imageKeys);
        var orphans = chunk.getItems().stream()
                .filter(o -> o.imageKey().filter(kept::contains).isEmpty())
                .map(StoredMedia::key)
                .toList();
        if (!orphans.isEmpty()) {
            inventory.delete(orphans);
            removed.increment(orphans.size());
        }
    }
}
