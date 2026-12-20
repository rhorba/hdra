package ma.hdra.jobs.adapter.batch;

import io.micrometer.core.instrument.Counter;
import java.time.Instant;
import java.util.ArrayList;
import ma.hdra.messaging.DeletedMessages;
import org.springframework.batch.infrastructure.item.Chunk;
import org.springframework.batch.infrastructure.item.ItemWriter;

/** Story 5.3: one guarded delete per chunk; the messaging module re-checks tombstone and cutoff in the filter. */
class DeletedMessagesWriter implements ItemWriter<String> {

    private final DeletedMessages messages;
    private final Instant cutoff;
    private final Counter removed;

    DeletedMessagesWriter(DeletedMessages messages, Instant cutoff, Counter removed) {
        this.messages = messages;
        this.cutoff = cutoff;
        this.removed = removed;
    }

    @Override
    public void write(Chunk<? extends String> chunk) {
        removed.increment(messages.purge(new ArrayList<>(chunk.getItems()), cutoff));
    }
}
