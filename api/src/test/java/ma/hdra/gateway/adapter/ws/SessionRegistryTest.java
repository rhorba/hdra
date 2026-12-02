package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

import org.junit.jupiter.api.Test;
import org.springframework.web.socket.WebSocketSession;

/** In-memory device → session map for this node (story 1.3; Redis routing joins in 2.1). */
class SessionRegistryTest {

    final SessionRegistry registry = new SessionRegistry();
    final WebSocketSession phone = mock(WebSocketSession.class);
    final WebSocketSession laptop = mock(WebSocketSession.class);

    @Test
    void keepsOneSessionPerDevice() {
        assertThat(registry.register("u-1", "phone", phone)).isEmpty();
        assertThat(registry.register("u-1", "laptop", laptop)).isEmpty();

        assertThat(registry.sessionsOf("u-1")).containsExactlyInAnyOrder(phone, laptop);
        assertThat(registry.sessionsOf("u-2")).isEmpty();
    }

    @Test
    void aReconnectFromTheSameDeviceReplacesAndReturnsTheOldSession() {
        var stale = mock(WebSocketSession.class);
        registry.register("u-1", "phone", stale);

        assertThat(registry.register("u-1", "phone", phone)).contains(stale);
        assertThat(registry.sessionsOf("u-1")).containsExactly(phone);
    }

    @Test
    void removeDropsTheUserOnceTheLastDeviceLeaves() {
        registry.register("u-1", "phone", phone);
        registry.register("u-1", "laptop", laptop);

        registry.remove("u-1", "phone", phone);
        assertThat(registry.sessionsOf("u-1")).containsExactly(laptop);

        registry.remove("u-1", "laptop", laptop);
        assertThat(registry.sessionsOf("u-1")).isEmpty();
        assertThat(registry.userCount()).isZero();
    }

    @Test
    void theReplacedSessionClosingLaterDoesNotEvictItsReplacement() {
        var stale = mock(WebSocketSession.class);
        registry.register("u-1", "phone", stale);
        registry.register("u-1", "phone", phone);

        registry.remove("u-1", "phone", stale);

        assertThat(registry.sessionsOf("u-1")).containsExactly(phone);
    }
}
