package ma.hdra.jobs.adapter.batch;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Set;
import ma.hdra.messaging.DeletedMessages;
import org.springframework.batch.infrastructure.item.ItemReader;

/**
 * Story 5.3: tombstones older than the cutoff, a page at a time. The writer removes each chunk before the next read,
 * so every page is simply "the oldest left": no cursor and no saved position, and a restart begins again from what is
 * still there. A page that repeats an id the last page returned means the delete made no progress, and the step fails
 * rather than loop.
 */
class DeletedMessagesReader implements ItemReader<String> {

    private final DeletedMessages messages;
    private final Instant cutoff;
    private final int pageSize;
    private final ArrayDeque<String> page = new ArrayDeque<>();
    private Set<String> lastPage = Set.of();
    private boolean done;

    DeletedMessagesReader(DeletedMessages messages, Instant cutoff, int pageSize) {
        this.messages = messages;
        this.cutoff = cutoff;
        this.pageSize = pageSize;
    }

    @Override
    public String read() {
        if (page.isEmpty() && !done) {
            var ids = messages.findDeletedBefore(cutoff, pageSize);
            if (ids.stream().anyMatch(lastPage::contains)) {
                throw new IllegalStateException("Deleted messages are read again: the last purge removed nothing");
            }
            lastPage = new HashSet<>(ids);
            page.addAll(ids);
            done = ids.size() < pageSize;
        }
        return page.poll();
    }
}
