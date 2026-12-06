package ma.hdra.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketHttpHeaders;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/** A test socket on {@code /ws}, authenticated with a {@link StubJwt} token. */
public class WsClient extends TextWebSocketHandler {

    public static final Duration WAIT = Duration.ofSeconds(5);

    private final BlockingQueue<String> received = new LinkedBlockingQueue<>();
    private WebSocketSession session;

    public static WsClient authenticated(int port, String userId, String deviceId) throws Exception {
        var client = new WsClient();
        client.session = new StandardWebSocketClient()
                .execute(client, new WebSocketHttpHeaders(), URI.create("ws://localhost:" + port + "/ws"))
                .get(WAIT.toSeconds(), TimeUnit.SECONDS);
        client.send("{\"type\":\"auth\",\"accessToken\":\"user:" + userId + "\",\"deviceId\":\"" + deviceId + "\"}");
        assertThat(client.next()).contains("\"authenticated\"");
        return client;
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        received.add(message.getPayload());
    }

    public void send(String text) throws Exception {
        session.sendMessage(new TextMessage(text));
    }

    public String next() throws InterruptedException {
        return next(WAIT);
    }

    public String next(Duration within) throws InterruptedException {
        var message = received.poll(within.toMillis(), TimeUnit.MILLISECONDS);
        assertThat(message).as("no frame within %s", within).isNotNull();
        return message;
    }

    /** The first frame matching {@code wanted} within {@code within}, skipping others (acks, pongs). */
    public String nextMatching(Predicate<String> wanted, Duration within) throws InterruptedException {
        long deadline = System.nanoTime() + within.toNanos();
        while (true) {
            long left = deadline - System.nanoTime();
            var message = left > 0 ? received.poll(left, TimeUnit.NANOSECONDS) : null;
            assertThat(message).as("no matching frame within %s", within).isNotNull();
            if (wanted.test(message)) {
                return message;
            }
        }
    }

    /** No frame matching {@code unwanted} arrives within {@code within}. */
    public void assertNone(Predicate<String> unwanted, Duration within) throws InterruptedException {
        long deadline = System.nanoTime() + within.toNanos();
        long left;
        while ((left = deadline - System.nanoTime()) > 0) {
            var message = received.poll(left, TimeUnit.NANOSECONDS);
            assertThat(message == null || !unwanted.test(message))
                    .as("unexpected frame %s", message)
                    .isTrue();
        }
    }

    public void close() throws Exception {
        session.close();
    }
}
