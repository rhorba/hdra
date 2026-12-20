package ma.hdra.jobs.adapter.batch;

import java.util.ArrayDeque;
import ma.hdra.media.MediaInventory;
import ma.hdra.media.MediaInventory.StoredMedia;
import org.springframework.batch.infrastructure.item.ItemReader;

/**
 * Story 5.3: every object under {@code media/}, page by page in key order. Deleting objects already listed does not
 * move the continuation token, so the listing stays complete while the writer works. No saved position: a restart
 * lists again from the start, and what was already removed is simply not there.
 */
class OrphanMediaReader implements ItemReader<StoredMedia> {

    private final MediaInventory inventory;
    private final int pageSize;
    private final ArrayDeque<StoredMedia> page = new ArrayDeque<>();
    private String token;
    private boolean done;

    OrphanMediaReader(MediaInventory inventory, int pageSize) {
        this.inventory = inventory;
        this.pageSize = pageSize;
    }

    @Override
    public StoredMedia read() {
        while (page.isEmpty() && !done) {
            var next = inventory.list(token, pageSize);
            page.addAll(next.objects());
            token = next.next();
            done = token == null;
        }
        return page.poll();
    }
}
