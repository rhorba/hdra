package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import ma.hdra.messaging.MessageSender;
import ma.hdra.receipts.ReceiptRecorder;
import ma.hdra.users.UserDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/** Story 4.3: the device-cap claim during auth, when the socket goes away meanwhile or Redis fails. */
@ExtendWith(OutputCaptureExtension.class)
class GatewayHandlerAuthTest {

    static final String AUTH = "{\"type\":\"auth\",\"accessToken\":\"t0k\",\"deviceId\":\"phone\"}";

    final RouteTable routes = mock(RouteTable.class);
    final SessionRegistry registry = new SessionRegistry(new SimpleMeterRegistry());
    final WebSocketSession session = mock(WebSocketSession.class);
    GatewayHandler handler;

    @BeforeEach
    void handler() {
        var jwtDecoder = mock(JwtDecoder.class);
        var now = Instant.now();
        when(jwtDecoder.decode("t0k"))
                .thenReturn(Jwt.withTokenValue("t0k")
                        .header("alg", "none")
                        .subject("amina-secret")
                        .issuedAt(now)
                        .expiresAt(now.plus(Duration.ofHours(1)))
                        .build());
        when(session.getId()).thenReturn("s-1");
        when(session.isOpen()).thenReturn(true);
        handler = new GatewayHandler(
                new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator()),
                registry,
                jwtDecoder,
                mock(MessageSender.class),
                mock(ReceiptRecorder.class),
                mock(TypingRelay.class),
                mock(SendRateLimiter.class),
                routes,
                mock(UserDirectory.class),
                new GatewayProperties(
                        List.of(),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60),
                        5,
                        Duration.ofSeconds(1)),
                ObservationRegistry.NOOP,
                new SimpleMeterRegistry());
        handler.afterConnectionEstablished(session);
    }

    @AfterEach
    void stopTimers() {
        handler.destroy();
    }

    @Test
    void aSocketClosedWhileItsRouteIsClaimedGivesTheSlotBack() throws Exception {
        when(routes.claim("amina-secret", "phone")).thenAnswer(call -> {
            handler.afterConnectionClosed(session, CloseStatus.NORMAL); // e.g. the auth deadline fired
            return true;
        });

        handler.handleTextMessage(session, new TextMessage(AUTH));

        verify(routes).release("amina-secret", "phone");
        assertThat(registry.sessionsOf("amina-secret")).isEmpty();
        verify(session, never()).sendMessage(any(WebSocketMessage.class));
    }

    @Test
    void theSlotIsKeptWhenAnotherSocketHereHoldsTheDevice() throws Exception {
        var other = mock(WebSocketSession.class);
        registry.register("amina-secret", "phone", other);
        when(routes.claim("amina-secret", "phone")).thenAnswer(call -> {
            handler.afterConnectionClosed(session, CloseStatus.NORMAL);
            return true;
        });

        handler.handleTextMessage(session, new TextMessage(AUTH));

        verify(routes, never()).release(any(), any());
        assertThat(registry.sessionsOf("amina-secret")).containsExactly(other);
        verify(session, never()).sendMessage(any(WebSocketMessage.class));
    }

    @Test
    void aClaimRedisCannotAnswerLetsTheSocketInAndLogsNoUserId(CapturedOutput output) throws Exception {
        when(routes.claim("amina-secret", "phone")).thenThrow(new RedisConnectionFailureException("redis down"));

        handler.handleTextMessage(session, new TextMessage(AUTH));

        assertThat(registry.sessionsOf("amina-secret")).hasSize(1);
        verify(session).sendMessage(new TextMessage("{\"type\":\"authenticated\",\"userId\":\"amina-secret\"}"));
        assertThat(output).contains("route claim failed: RedisConnectionFailureException");
        assertThat(output.getAll().lines().filter(line -> line.contains("route claim failed")))
                .noneMatch(line -> line.contains("amina-secret"));
    }
}
