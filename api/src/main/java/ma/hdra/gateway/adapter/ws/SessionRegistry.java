package ma.hdra.gateway.adapter.ws;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.WebSocketSession;

/**
 * Authenticated sockets on this node: userId → deviceId → session. One session per device; a reconnect replaces
 * the old one. Cross-node routing lives in {@link RouteTable} (story 2.1).
 * Story 6.3: the {@code ws.connections} gauge counts them.
 */
@Component
class SessionRegistry {

    private final Map<String, Map<String, WebSocketSession>> byUser = new ConcurrentHashMap<>();

    SessionRegistry(MeterRegistry meters) {
        Gauge.builder("ws.connections", this, SessionRegistry::deviceCount)
                .description("Authenticated sockets (devices, not users) on this node")
                .register(meters);
    }

    /** @return the session this device had before, which the caller should close */
    Optional<WebSocketSession> register(String userId, String deviceId, WebSocketSession session) {
        var replaced = new AtomicReference<WebSocketSession>();
        byUser.compute(userId, (id, devices) -> {
            var map = devices != null ? devices : new ConcurrentHashMap<String, WebSocketSession>();
            replaced.set(map.put(deviceId, session));
            return map;
        });
        return Optional.ofNullable(replaced.get());
    }

    /** Removes the device only if it still maps to this session, so a replaced socket closing late is harmless. */
    void remove(String userId, String deviceId, WebSocketSession session) {
        byUser.computeIfPresent(userId, (id, devices) -> {
            devices.remove(deviceId, session);
            return devices.isEmpty() ? null : devices;
        });
    }

    Optional<WebSocketSession> session(String userId, String deviceId) {
        var devices = byUser.get(userId);
        return devices == null ? Optional.empty() : Optional.ofNullable(devices.get(deviceId));
    }

    Collection<WebSocketSession> sessionsOf(String userId) {
        var devices = byUser.get(userId);
        return devices == null ? List.of() : List.copyOf(devices.values());
    }

    private int deviceCount() {
        return byUser.values().stream().mapToInt(Map::size).sum();
    }

    int userCount() {
        return byUser.size();
    }
}
