package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import ma.hdra.TestcontainersConfiguration;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** Story 1.3: /ws protocol, auth deadline, token expiry, frame validation (test strategy §WebSocket). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = "hdra.gateway.auth-deadline=1s")
@Import({TestcontainersConfiguration.class, GatewayIT.StubJwt.class})
class GatewayIT {

    static final Duration WAIT = Duration.ofSeconds(5);

    /**
     * {@code user:<sub>} lives an hour, {@code short:<sub>} two seconds, {@code down:} fails like an unreachable
     * Keycloak; anything else is a bad token.
     */
    @TestConfiguration(proxyBeanMethods = false)
    static class StubJwt {
        @Bean
        JwtDecoder jwtDecoder() {
            return token -> {
                var parts = token.split(":", 2);
                var ttl = switch (parts[0]) {
                    case "user" -> Duration.ofHours(1);
                    case "short" -> Duration.ofSeconds(2);
                    case "down" -> throw new IllegalStateException("issuer unreachable");
                    default -> throw new BadJwtException("bad token");
                };
                var now = Instant.now();
                return Jwt.withTokenValue(token)
                        .header("alg", "none")
                        .subject(parts[1])
                        .issuedAt(now)
                        .expiresAt(now.plus(ttl))
                        .build();
            };
        }
    }

    @LocalServerPort
    int port;

    @Autowired
    SessionRegistry registry;

    @Autowired
    GatewayHandler handler;

    @Test
    void authenticatesThenAnswersPings() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:alice\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"authenticated\",\"userId\":\"alice\"}");
        assertThat(registry.sessionsOf("alice")).hasSize(1);

        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closesWhenNoAuthArrivesBeforeTheDeadline() throws Exception {
        var client = connect();

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void closesOnAnInvalidToken() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"forged\",\"deviceId\":\"web-1\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void asksTheClientToRetryLaterWhenTokensCannotBeVerified() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"down:x\",\"deviceId\":\"web-1\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4503);
    }

    @Test
    void closesOnAnyFrameBeforeAuth() throws Exception {
        var client = connect();

        client.send("{\"type\":\"ping\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
        assertThat(client.received).isEmpty();
    }

    @Test
    void closesOnAMalformedFrameBeforeAuth() throws Exception {
        var client = connect();

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:alice\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
    }

    @Test
    void answersABadFrameAfterAuthWithAnErrorAndKeepsTheSocket() throws Exception {
        var client = authenticated("bob", "web-1");

        client.send("{\"type\":\"teleport\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"UNKNOWN_TYPE\"}");

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:bob\",\"deviceId\":\"bad id!\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");

        client.send("not json");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"MALFORMED\"}");

        client.send("{\"type\":\"auth\",\"accessToken\":\"user:bob\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"error\",\"code\":\"ALREADY_AUTHENTICATED\"}");

        client.send("{\"type\":\"ping\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closesWithTooBigOnAFrameOverSixteenKilobytes() throws Exception {
        var client = authenticated("carol", "web-1");

        client.send("{\"type\":\"ping\",\"pad\":\"" + "x".repeat(FrameCodec.MAX_FRAME_BYTES) + "\"}");

        assertThat(client.closeStatus().getCode()).isEqualTo(CloseStatus.TOO_BIG_TO_PROCESS.getCode());
    }

    @Test
    void closesWhenTheTokenExpires() throws Exception {
        var client = connect();
        client.send("{\"type\":\"auth\",\"accessToken\":\"short:dave\",\"deviceId\":\"web-1\"}");
        assertThat(client.next()).contains("authenticated");

        assertThat(client.closeStatus().getCode()).isEqualTo(4401);
        awaitTrue(() -> registry.sessionsOf("dave").isEmpty());
    }

    @Test
    void aReconnectFromTheSameDeviceClosesTheOldSocket() throws Exception {
        var first = authenticated("erin", "phone");
        var staleId = registry.sessionsOf("erin").iterator().next().getId();

        var second = authenticated("erin", "phone");
        assertThat(first.closeStatus().getCode()).isEqualTo(4409);

        // Only once the server has processed the old socket's close is "it did not evict the new one" proven.
        awaitTrue(() -> !handler.tracks(staleId));
        assertThat(registry.sessionsOf("erin"))
                .singleElement()
                .satisfies(s -> assertThat(s.getId()).isNotEqualTo(staleId));
        second.send("{\"type\":\"ping\"}");
        assertThat(second.next()).isEqualTo("{\"type\":\"pong\"}");
        second.close();
    }

    @Test
    void acceptsFramesAboveTheContainerDefaultUpToSixteenKilobytes() throws Exception {
        var client = authenticated("gina", "web-1");

        // Tomcat's default buffer is 8 KB; this frame only arrives if the 16 KB limit was applied.
        client.send("{\"type\":\"ping\",\"pad\":\"" + "x".repeat(12 * 1024) + "\"}");

        assertThat(client.next()).isEqualTo("{\"type\":\"pong\"}");
        client.close();
    }

    @Test
    void closingTheSocketLeavesTheRegistry() throws Exception {
        var phone = authenticated("frank", "phone");
        var laptop = authenticated("frank", "laptop");
        assertThat(registry.sessionsOf("frank")).hasSize(2);

        phone.close();
        awaitTrue(() -> registry.sessionsOf("frank").size() == 1);
        laptop.close();
        awaitTrue(() -> registry.sessionsOf("frank").isEmpty());
    }

    @Test
    void refusesTheHandshakeFromAForeignOrigin() {
        var headers = new WebSocketHttpHeaders();
        headers.setOrigin("https://evil.example");

        assertThatThrownBy(() -> new StandardWebSocketClient()
                        .execute(new TestClient(), headers, uri())
                        .get(WAIT.toSeconds(), TimeUnit.SECONDS))
                .isInstanceOf(ExecutionException.class);
    }

    private TestClient authenticated(String userId, String deviceId) throws Exception {
        var client = connect();
        client.send("{\"type\":\"auth\",\"accessToken\":\"user:" + userId + "\",\"deviceId\":\"" + deviceId + "\"}");
        assertThat(client.next()).isEqualTo("{\"type\":\"authenticated\",\"userId\":\"" + userId + "\"}");
        return client;
    }

    private TestClient connect() throws Exception {
        var client = new TestClient();
        client.session = new StandardWebSocketClient()
                .execute(client, new WebSocketHttpHeaders(), uri())
                .get(WAIT.toSeconds(), TimeUnit.SECONDS);
        return client;
    }

    private URI uri() {
        return URI.create("ws://localhost:" + port + "/ws");
    }

    private static void awaitTrue(BooleanSupplier condition) throws InterruptedException {
        var deadline = Instant.now().plus(WAIT);
        while (!condition.getAsBoolean()) {
            assertThat(Instant.now()).as("condition not met within %s", WAIT).isBefore(deadline);
            Thread.sleep(50);
        }
    }

    static class TestClient extends TextWebSocketHandler {
        final BlockingQueue<String> received = new LinkedBlockingQueue<>();
        final CompletableFuture<CloseStatus> closed = new CompletableFuture<>();
        WebSocketSession session;

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            received.add(message.getPayload());
        }

        @Override
        public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
            closed.complete(status);
        }

        void send(String text) throws Exception {
            session.sendMessage(new TextMessage(text));
        }

        String next() throws InterruptedException {
            var message = received.poll(WAIT.toSeconds(), TimeUnit.SECONDS);
            assertThat(message).as("no frame within %s", WAIT).isNotNull();
            return message;
        }

        CloseStatus closeStatus() throws Exception {
            return closed.get(WAIT.toSeconds(), TimeUnit.SECONDS);
        }

        void close() throws Exception {
            session.close();
        }
    }
}
