package ma.hdra.fanout.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MessageStored;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Story 6.3: {@code fanout.lag}, from the record's Kafka timestamp to the listener receiving it. */
class FanoutListenerTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";

    final MockClock clock = new MockClock();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    final ConversationMembers members = mock(ConversationMembers.class);
    final LiveDelivery delivery = mock(LiveDelivery.class);
    final JsonMapper json = JsonMapper.builder().build();
    final FanoutListener listener = new FanoutListener(members, delivery, json, meters);
    final MessageStored event =
            new MessageStored(CONVERSATION, 4, "amina", "phone", "m-4", "TEXT", new byte[] {1}, 1, Instant.EPOCH);

    @Test
    void theLagIsTheRecordsAgeOnArrivalNotTheTimeSpentHandlingIt() {
        clock.add(Duration.ofMinutes(1)); // MockClock starts at 1 ms: a record's timestamp is never negative
        when(members.recipientsOf(CONVERSATION, 4)).thenAnswer(call -> {
            clock.add(Duration.ofSeconds(3));
            return List.of("youssef");
        });

        listener.onMessageStored(json.writeValueAsString(event), clock.wallTime() - 250);

        verify(delivery).deliver(event, List.of("youssef"));
        assertThat(lag().count()).isEqualTo(1);
        assertThat(lag().totalTime(TimeUnit.MILLISECONDS)).isEqualTo(250);
        assertThat(lag().getId().getTags()).isEmpty();
        assertThat(lag().takeSnapshot().histogramCounts()).isNotEmpty().hasSizeLessThanOrEqualTo(10);
    }

    /** Story 6.6: no read per message, and the list goes no further than this node. */
    @Test
    void recipientsNamedInTheEventAreUsedWithoutAskingForTheMembers() {
        var named = new MessageStored(
                CONVERSATION,
                4,
                "amina",
                "phone",
                "m-4",
                "TEXT",
                new byte[] {1},
                1,
                Instant.EPOCH,
                null,
                null,
                List.of("amina", "youssef"));

        listener.onMessageStored(json.writeValueAsString(named), clock.wallTime());

        verify(delivery).deliver(event, List.of("amina", "youssef"));
        verifyNoInteractions(members);
    }

    /** The producing node's clock may run ahead of this one's. */
    @Test
    void aRecordFromThisNodesFutureCountsAsZero() {
        listener.onMessageStored(json.writeValueAsString(event), clock.wallTime() + 40);

        assertThat(lag().count()).isEqualTo(1);
        assertThat(lag().totalTime(TimeUnit.MILLISECONDS)).isZero();
    }

    @Test
    void aRecordWithoutATimestampIsDeliveredButHasNoLag() {
        when(members.recipientsOf(CONVERSATION, 4)).thenReturn(List.of("youssef"));

        listener.onMessageStored(json.writeValueAsString(event), ConsumerRecord.NO_TIMESTAMP);

        verify(delivery).deliver(event, List.of("youssef"));
        assertThat(lag().count()).isZero();
    }

    /** It was received all the same; the failure still reaches Spring Kafka's error handler. */
    @Test
    void anUnreadableRecordStillHasALag() {
        assertThatThrownBy(() -> listener.onMessageStored("not json", clock.wallTime()))
                .isInstanceOf(RuntimeException.class);

        assertThat(lag().count()).isEqualTo(1);
    }

    private Timer lag() {
        return meters.get("fanout.lag").timer();
    }
}
