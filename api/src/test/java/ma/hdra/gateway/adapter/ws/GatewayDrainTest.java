package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import java.time.Duration;
import java.util.List;
import ma.hdra.messaging.MessageSender;
import ma.hdra.receipts.ReceiptRecorder;
import ma.hdra.users.UserDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.WebSocketSession;

/** Story 6.1: on shutdown every socket is told {@code 4503} and new ones are turned away. */
class GatewayDrainTest {

    final GatewayProperties properties = new GatewayProperties(
            List.of(), Duration.ofSeconds(5), Duration.ofSeconds(60), Duration.ofSeconds(60), 5, Duration.ofSeconds(2));
    final GatewayHandler handler = new GatewayHandler(
            new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator()),
            new SessionRegistry(new SimpleMeterRegistry()),
            mock(JwtDecoder.class),
            mock(MessageSender.class),
            mock(ReceiptRecorder.class),
            mock(TypingRelay.class),
            mock(SendRateLimiter.class),
            mock(RouteTable.class),
            mock(UserDirectory.class),
            properties,
            ObservationRegistry.NOOP,
            new SimpleMeterRegistry());

    @AfterEach
    void stopTimers() {
        handler.destroy();
    }

    /** A socket whose close is processed at once, as the container does after the close handshake. */
    WebSocketSession socket(String id, boolean closesAtOnce) throws Exception {
        var session = mock(WebSocketSession.class);
        when(session.getId()).thenReturn(id);
        when(session.isOpen()).thenReturn(true);
        if (closesAtOnce) {
            doAnswer(call -> {
                        handler.afterConnectionClosed(session, call.getArgument(0));
                        return null;
                    })
                    .when(session)
                    .close(any(CloseStatus.class));
        }
        return session;
    }

    @Test
    void everyOpenSocketIsClosedWithServerRestartingAndTheDrainReturnsOnceTheyAreGone() throws Exception {
        var phone = socket("s-1", true);
        var laptop = socket("s-2", true);
        handler.afterConnectionEstablished(phone);
        handler.afterConnectionEstablished(laptop);

        var started = System.nanoTime();
        assertThat(handler.drain(Duration.ofSeconds(5))).isZero();

        verify(phone).close(GatewayHandler.SERVER_RESTARTING);
        verify(laptop).close(GatewayHandler.SERVER_RESTARTING);
        assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(2));
        assertThat(GatewayHandler.SERVER_RESTARTING.getCode()).isEqualTo(4503);
    }

    @Test
    void aSocketOpenedDuringTheDrainIsTurnedAway() throws Exception {
        handler.drain(Duration.ZERO);
        var late = socket("s-3", true);

        handler.afterConnectionEstablished(late);

        verify(late).close(GatewayHandler.SERVER_RESTARTING);
        assertThat(handler.tracks("s-3")).isFalse();
    }

    @Test
    void aSocketThatNeverFinishesClosingEndsTheWaitAtTheTimeout() throws Exception {
        handler.afterConnectionEstablished(socket("s-4", false));

        var started = System.nanoTime();
        assertThat(handler.drain(Duration.ofMillis(300))).isEqualTo(1);

        assertThat(Duration.ofNanos(System.nanoTime() - started)).isGreaterThanOrEqualTo(Duration.ofMillis(300));
    }

    @Test
    void theLifecycleDrainsOnStopAndStopsFirst() throws Exception {
        var phone = socket("s-5", true);
        handler.afterConnectionEstablished(phone);
        var drain = new GatewayDrain(handler, properties);

        drain.start();
        assertThat(drain.isRunning()).isTrue();
        drain.stop();

        assertThat(drain.isRunning()).isFalse();
        verify(phone).close(GatewayHandler.SERVER_RESTARTING);
        assertThat(drain.getPhase()).isEqualTo(Integer.MAX_VALUE);
    }

    /** A stopped context can be started again (Spring's test context cache pauses idle contexts this way). */
    @Test
    void aRestartedLifecycleAcceptsSocketsAgain() throws Exception {
        var drain = new GatewayDrain(handler, properties);
        drain.start();
        drain.stop();

        drain.start();
        var next = socket("s-7", true);
        handler.afterConnectionEstablished(next);

        verify(next, never()).close(any(CloseStatus.class));
        assertThat(handler.tracks("s-7")).isTrue();
    }

    @Test
    void theLifecycleReportsSocketsStillClosing() throws Exception {
        handler.afterConnectionEstablished(socket("s-6", false));
        var drain = new GatewayDrain(
                handler,
                new GatewayProperties(
                        List.of(),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60),
                        5,
                        Duration.ofMillis(100)));

        drain.start();
        drain.stop();

        assertThat(drain.isRunning()).isFalse();
    }
}
