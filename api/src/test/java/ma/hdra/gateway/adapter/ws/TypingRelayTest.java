package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import ma.hdra.messaging.ConversationMembers;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** Review 2.3: a typing flood with made-up ids costs neither throttle memory nor concurrent Mongo reads. */
class TypingRelayTest {

    final TypingThrottle throttle = new TypingThrottle(Duration.ofSeconds(3), System::nanoTime);
    final List<String> lookups = new ArrayList<>();
    final ConversationMembers members = (conversationId, seq) -> {
        lookups.add(conversationId);
        return List.of("amina", "youssef");
    };
    // Never reached on these paths: only a member's typing is pushed.
    final TypingRelay relay = new TypingRelay(throttle, members, null);

    @AfterEach
    void stop() {
        throttle.destroy();
    }

    @Test
    void anIdThatIsNotAnObjectIdNeverReachesTheThrottleOrMongo() {
        for (var id : List.of("nope", "z".repeat(24), "a".repeat(16_000), new ObjectId().toHexString() + "0")) {
            relay.typing("stranger", id);

            assertThat(throttle.isTracked("stranger", id)).isFalse();
        }
        assertThat(lookups).isEmpty();
    }

    @Test
    void aNonMemberIsLookedUpOnTheCallersThreadOncePerIntervalAndNeverPushed() {
        var id = new ObjectId().toHexString();

        relay.typing("stranger", id);
        relay.typing("stranger", id);

        assertThat(lookups).containsExactly(id); // synchronous, and the repeat was throttled
    }
}
