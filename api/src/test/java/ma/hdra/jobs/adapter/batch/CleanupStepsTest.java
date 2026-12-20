package ma.hdra.jobs.adapter.batch;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import ma.hdra.media.MediaInventory;
import ma.hdra.media.MediaInventory.StoredMedia;
import ma.hdra.messaging.DeletedMessages;
import ma.hdra.messaging.MediaReferences;
import org.junit.jupiter.api.Test;
import org.springframework.batch.infrastructure.item.Chunk;

/** Story 5.3: the readers, processor and writers of both cleanup steps, on in-memory fakes. */
class CleanupStepsTest {

    static final Instant CUTOFF = Instant.parse("2026-11-20T00:00:00Z");

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    /** Tombstones by id, each with its deletion time; purge honours the cutoff as Mongo's filter does. */
    static class FakeDeleted implements DeletedMessages {
        final LinkedHashMap<String, Instant> tombstones = new LinkedHashMap<>();
        final List<Integer> pageSizes = new ArrayList<>();
        boolean purgeRemovesNothing;

        @Override
        public List<String> findDeletedBefore(Instant cutoff, int limit) {
            pageSizes.add(limit);
            return tombstones.entrySet().stream()
                    .filter(e -> e.getValue().isBefore(cutoff))
                    .map(e -> e.getKey())
                    .limit(limit)
                    .toList();
        }

        @Override
        public long purge(List<String> ids, Instant cutoff) {
            if (purgeRemovesNothing) {
                return 0;
            }
            long removed = 0;
            for (var id : ids) {
                var at = tombstones.get(id);
                if (at != null && at.isBefore(cutoff)) {
                    tombstones.remove(id);
                    removed++;
                }
            }
            return removed;
        }
    }

    @Test
    void readsPageByPageWhileTheWriterRemovesEachChunk() throws Exception {
        var store = new FakeDeleted();
        for (int i = 0; i < 7; i++) {
            store.tombstones.put("m" + i, CUTOFF.minusSeconds(100 + i));
        }
        store.tombstones.put("young", CUTOFF.plusSeconds(1));
        var reader = new DeletedMessagesReader(store, CUTOFF, 3);
        var writer = new DeletedMessagesWriter(store, CUTOFF, meters.counter("removed"));

        var chunks = 0;
        while (true) {
            var chunk = new Chunk<String>();
            for (int i = 0; i < 3; i++) {
                var id = reader.read();
                if (id == null) {
                    break;
                }
                chunk.add(id);
            }
            if (chunk.isEmpty()) {
                break;
            }
            writer.write(chunk);
            chunks++;
        }

        assertThat(chunks).isEqualTo(3);
        assertThat(store.tombstones).containsOnlyKeys("young");
        assertThat(meters.counter("removed").count()).isEqualTo(7);
        // The last page was short, so the reader stopped without asking again.
        assertThat(store.pageSizes).hasSize(3);
        assertThat(reader.read()).isNull();
    }

    @Test
    void aPageThatRepeatsTheLastOneFailsInsteadOfLooping() throws Exception {
        var store = new FakeDeleted();
        store.tombstones.put("a", CUTOFF.minusSeconds(5));
        store.tombstones.put("b", CUTOFF.minusSeconds(4));
        store.purgeRemovesNothing = true;
        var reader = new DeletedMessagesReader(store, CUTOFF, 2);
        var writer = new DeletedMessagesWriter(store, CUTOFF, meters.counter("removed"));

        var chunk = new Chunk<>(reader.read(), reader.read());
        writer.write(chunk);

        assertThatThrownBy(reader::read)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("removed nothing");
    }

    @Test
    void nothingToReadIsAnEmptyStep() {
        var reader = new DeletedMessagesReader(new FakeDeleted(), CUTOFF, 500);

        assertThat(reader.read()).isNull();
        assertThat(reader.read()).isNull();
    }

    /** Pages served as given; deletes recorded. */
    static class FakeInventory implements MediaInventory {
        final List<Page> pages = new ArrayList<>();
        final List<String> tokens = new ArrayList<>();
        final List<List<String>> deletes = new ArrayList<>();

        @Override
        public Page list(String token, int limit) {
            tokens.add(token);
            var index = token == null ? 0 : Integer.parseInt(token);
            return pages.get(index);
        }

        @Override
        public void delete(List<String> keys) {
            deletes.add(List.copyOf(keys));
        }
    }

    static StoredMedia stored(String key, Instant lastModified) {
        var image = key.startsWith("media/") ? Optional.of(key.replace("-thumb", "")) : Optional.<String>empty();
        return new StoredMedia(key, lastModified, image);
    }

    @Test
    void theListingFollowsTokensAndSkipsEmptyPages() {
        var inventory = new FakeInventory();
        var old = CUTOFF.minusSeconds(60);
        inventory.pages.add(new MediaInventory.Page(List.of(stored("media/a", old)), "1"));
        inventory.pages.add(new MediaInventory.Page(List.of(), "2"));
        inventory.pages.add(new MediaInventory.Page(List.of(stored("media/b", old), stored("media/c", old)), null));
        var reader = new OrphanMediaReader(inventory, 2);

        var keys = new ArrayList<String>();
        for (var item = reader.read(); item != null; item = reader.read()) {
            keys.add(item.key());
        }

        assertThat(keys).containsExactly("media/a", "media/b", "media/c");
        assertThat(inventory.tokens).containsExactly(null, "1", "2");
        assertThat(reader.read()).isNull();
        assertThat(inventory.tokens).hasSize(3);
    }

    @Test
    void onlyOldObjectsInsideTheLayoutReachTheWriter() {
        var processor = new OrphanMediaProcessor(CUTOFF);

        assertThat(processor.process(stored("media/a", CUTOFF.minusMillis(1)))).isNotNull();
        assertThat(processor.process(stored("media/a", CUTOFF))).isNull();
        assertThat(processor.process(stored("media/a", CUTOFF.plusSeconds(1)))).isNull();
        assertThat(processor.process(stored("other", CUTOFF.minus(Duration.ofDays(9)))))
                .isNull();
    }

    @Test
    void aChunkDeletesWhatNoMessagePointsAtWithOneLookup() throws Exception {
        var lookups = new ArrayList<Collection<String>>();
        MediaReferences references = keys -> {
            lookups.add(List.copyOf(keys));
            return new HashSet<>(Set.of("media/kept"));
        };
        var inventory = new FakeInventory();
        var writer = new OrphanMediaWriter(references, inventory, meters.counter("removed"));
        var old = CUTOFF.minusSeconds(60);

        writer.write(new Chunk<>(
                stored("media/kept", old),
                stored("media/kept-thumb", old),
                stored("media/gone", old),
                stored("media/gone-thumb", old),
                stored("media/lonely-thumb", old)));

        assertThat(lookups).hasSize(1);
        assertThat(lookups.get(0)).containsExactly("media/kept", "media/gone", "media/lonely");
        assertThat(inventory.deletes).containsExactly(List.of("media/gone", "media/gone-thumb", "media/lonely-thumb"));
        assertThat(meters.counter("removed").count()).isEqualTo(3);
    }

    @Test
    void aChunkWhereEverythingIsReferencedDeletesNothing() throws Exception {
        MediaReferences references = keys -> new HashSet<>(keys);
        var inventory = new FakeInventory();
        var writer = new OrphanMediaWriter(references, inventory, meters.counter("removed"));

        writer.write(new Chunk<>(stored("media/kept", CUTOFF), stored("media/kept-thumb", CUTOFF)));

        assertThat(inventory.deletes).isEmpty();
        assertThat(meters.counter("removed").count()).isZero();
    }

    @Test
    void cutoffsCountBackFromTheRunDatesMidnightInTheZone() {
        assertThat(RunDate.cutoff("2026-12-20", "UTC", Duration.ofDays(30)))
                .isEqualTo(Instant.parse("2026-11-20T00:00:00Z"));
        assertThat(RunDate.cutoff("2026-12-20", "Africa/Casablanca", Duration.ofHours(24)))
                .isEqualTo(Instant.parse("2026-12-18T23:00:00Z"));
    }

    @Test
    void propertiesRejectChunksS3CannotDeleteAndAnOrphanAgeShorterThanAnUpload() {
        assertThatThrownBy(() -> properties(1001, Duration.ofHours(24))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties(0, Duration.ofHours(24))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> properties(500, Duration.ofMinutes(59))).isInstanceOf(IllegalArgumentException.class);
        assertThat(properties(1000, Duration.ofHours(1)).chunkSize()).isEqualTo(1000);
    }

    static JobsProperties properties(int chunkSize, Duration orphanAge) {
        return new JobsProperties(
                true, "0 30 3 * * *", "UTC", Duration.ofDays(30), orphanAge, chunkSize, Duration.ofHours(2));
    }
}
