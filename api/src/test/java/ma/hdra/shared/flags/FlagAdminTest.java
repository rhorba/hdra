package ma.hdra.shared.flags;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import ma.hdra.shared.flags.FeatureFlagsTest.FakeStore;
import ma.hdra.shared.flags.FeatureFlagsTest.MutableClock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

/**
 * Story 5.1: admin saves are stamped, logged with who saved them, read back uncached and sorted, and drop the cached
 * flags at once.
 */
@ExtendWith(OutputCaptureExtension.class)
class FlagAdminTest {

    final FakeStore store = new FakeStore();
    final MutableClock clock = new MutableClock();
    final FeatureFlags flags = new FeatureFlags(store, clock, Duration.ofHours(1), new SimpleMeterRegistry());
    final List<String> published = new ArrayList<>();
    final FlagAdmin admin = new FlagAdmin(store, flags, clock, published::add);

    @Test
    void saveStampsTheFlagToTheMillisecondAndStoresIt() {
        clock.now = FeatureFlagsTest.T0.plusNanos(1_234_567);

        var saved = admin.save("root", "ai-summary", true, 30, Set.of("amina"));

        assertThat(saved)
                .isEqualTo(new FeatureFlag("ai-summary", true, 30, Set.of("amina"), FeatureFlagsTest.T0.plusMillis(1)));
        assertThat(store.flags).containsExactly(saved);
    }

    @Test
    void aSaveIsLoggedWithTheActorAndTheAllowListCountNotItsIds(CapturedOutput output) {
        admin.save("admin-sub", "ai-summary", true, 30, Set.of("amina-id", "youssef-id"));

        assertThat(output)
                .contains("Flag saved: name=ai-summary enabled=true percent=30 allowUsers=2 by=admin-sub")
                .doesNotContain("amina-id")
                .doesNotContain("youssef-id");
    }

    @Test
    void aNullAllowListMeansNone() {
        assertThat(admin.save("root", "ai-summary", true, 30, null).allowUsers())
                .isEmpty();
    }

    @Test
    void allReadsTheStoreSortedByName() {
        admin.save("root", "b", true, 0, Set.of());
        admin.save("root", "a", true, 0, Set.of());
        var loadsBefore = store.loads.get();

        assertThat(admin.all()).extracting(FeatureFlag::name).containsExactly("a", "b");
        assertThat(store.loads.get()).as("not the cache").isEqualTo(loadsBefore + 1);
    }

    @Test
    void aSaveIsSeenWithinTheTtl() {
        assertThat(flags.isOn("ai-summary", "amina")).isFalse(); // cached for an hour

        admin.save("root", "ai-summary", true, 0, Set.of("amina"));

        assertThat(flags.isOn("ai-summary", "amina")).isTrue();
        assertThat(flags.enabledFor("amina")).isEqualTo(new java.util.TreeSet<>(List.of("ai-summary")));
    }

    @Test
    void aSaveAnnouncesTheFlagNameToOtherPods() {
        admin.save("root", "ai-summary", true, 0, Set.of());

        assertThat(published).containsExactly("ai-summary");
    }

    /** The broadcast is best effort: the save stands, this pod sees it, other pods catch up within the TTL. */
    @Test
    void aFailedBroadcastDoesNotFailTheSave(CapturedOutput output) {
        var failing = new FlagAdmin(store, flags, clock, name -> {
            throw new IllegalStateException("redis down");
        });
        assertThat(flags.isOn("ai-summary", "amina")).isFalse(); // cached for an hour

        var saved = failing.save("root", "ai-summary", true, 0, Set.of("amina"));

        assertThat(store.flags).containsExactly(saved);
        assertThat(flags.isOn("ai-summary", "amina")).as("this pod").isTrue();
        assertThat(output)
                .contains("WARN")
                .contains("Flag change not broadcast: name=ai-summary (IllegalStateException: redis down)");
    }
}
