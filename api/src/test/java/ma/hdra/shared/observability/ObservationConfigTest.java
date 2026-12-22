package ma.hdra.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.DefaultListableBeanFactory;
import org.springframework.http.server.observation.ServerRequestObservationContext;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * The traffic-only predicate (story 6.3, ported from Nuzul). A dropped scheduled run, or no observation at all (a
 * migration, a key rewrap, a receipt frame), leaves no real parent, so its Mongo commands must not become root traces.
 */
class ObservationConfigTest {

    private ObservationRegistry registry;

    @BeforeEach
    void registryWithThePredicate() {
        registry = ObservationRegistry.create();
        registry.observationConfig().observationHandler(context -> true);
        var beans = new DefaultListableBeanFactory();
        beans.registerSingleton("observationRegistry", registry);
        registry.observationConfig()
                .observationPredicate(
                        new ObservationConfig().trafficOnly(beans.getBeanProvider(ObservationRegistry.class)));
    }

    @Test
    void actuatorRequestsAreDropped() {
        assertThat(request("/actuator/health").isNoop()).isTrue();
        assertThat(request("/actuator/prometheus").isNoop()).isTrue();
    }

    @Test
    void otherRequestsAreKept() {
        var request = request("/api/v1/conversations");
        assertThat(request.isNoop()).isFalse();
        request.stop();
    }

    @Test
    void scheduledRunsAreDropped() {
        assertThat(Observation.start(ObservationConfig.SCHEDULED_TASK, registry).isNoop())
                .isTrue();
    }

    @Test
    void mongoCommandsInsideADroppedScheduledRunAreDropped() {
        var run = Observation.start(ObservationConfig.SCHEDULED_TASK, registry);

        try (var ignored = run.openScope()) {
            assertThat(Observation.start("mongodb.operation", registry).isNoop())
                    .isTrue();
            assertThat(Observation.start("mongodb.command", registry).isNoop()).isTrue();
        }
    }

    @Test
    void mongoCommandsWithNothingAroundThemAreDropped() {
        assertThat(Observation.start("mongodb.command", registry).isNoop()).isTrue();
    }

    @Test
    void mongoCommandsInsideAWebSocketSendAreKept() {
        var send = Observation.start("ws.send", registry);
        assertThat(send.isNoop()).isFalse();

        try (var ignored = send.openScope()) {
            assertThat(Observation.start("mongodb.command", registry).isNoop()).isFalse();
        } finally {
            send.stop();
        }
    }

    @Test
    void redisCommandsAreDropped() {
        assertThat(Observation.start(ObservationConfig.LETTUCE, registry).isNoop())
                .isTrue();
    }

    @Test
    void securityUnderADroppedActuatorRequestIsDropped() {
        var dropped = request("/actuator/health");

        try (var ignored = dropped.openScope()) {
            assertThat(Observation.start("spring.security.filterchains", registry)
                            .isNoop())
                    .isTrue();
        }
    }

    @Test
    void securityOfARealRequestIsKept() {
        var request = request("/ws");

        try (var ignored = request.openScope()) {
            assertThat(Observation.start("spring.security.filterchains", registry)
                            .isNoop())
                    .isFalse();
        } finally {
            request.stop();
        }
    }

    @Test
    void otherObservationsAreKept() {
        for (var name : java.util.List.of("ws.send", "ws.push", "spring.kafka.listener", "spring.kafka.template")) {
            var observation = Observation.start(name, registry);
            assertThat(observation.isNoop()).as(name).isFalse();
            observation.stop();
        }
    }

    private Observation request(String uri) {
        var context = new ServerRequestObservationContext(
                new MockHttpServletRequest("GET", uri), new MockHttpServletResponse());
        return Observation.start("http.server.requests", () -> context, registry);
    }
}
