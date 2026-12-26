package ma.hdra.fanout.adapter.event;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.Set;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationChanged;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;

/** Story 7.1: a group change is handed to the gateway, and Redis being down never reaches the request. */
class ConversationFanoutTest {

    final LiveDelivery delivery = mock(LiveDelivery.class);
    final ConversationFanout fanout = new ConversationFanout(delivery);
    final ConversationChanged change = new ConversationChanged("c-1", Set.of("amina", "youssef"));

    @Test
    void aChangeIsDelivered() {
        fanout.onConversationChanged(change);

        verify(delivery, timeout(2_000)).deliverConversationChanged(change);
    }

    @Test
    void redisDownIsSwallowed() {
        doThrow(new RedisConnectionFailureException("down")).when(delivery).deliverConversationChanged(change);

        assertThatCode(() -> fanout.onConversationChanged(change)).doesNotThrowAnyException();
        verify(delivery, timeout(2_000)).deliverConversationChanged(change);
    }
}
