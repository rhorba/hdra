package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

/** Story 2.1 review: one stuck socket must not hold up pushes to the others; each socket keeps its order. */
class SerialSenderTest {

    final CountDownLatch unstick = new CountDownLatch(1);

    @AfterEach
    void release() {
        unstick.countDown();
    }

    @Test
    void aStuckSocketDoesNotDelayAnotherOne() throws Exception {
        var stuck = session();
        doAnswer(call -> {
                    unstick.await(); // a half-open client: the write never completes
                    return null;
                })
                .when(stuck)
                .sendMessage(any());
        var healthy = session();
        var arrived = new CountDownLatch(1);
        doAnswer(call -> {
                    arrived.countDown();
                    return null;
                })
                .when(healthy)
                .sendMessage(any());

        SerialSender.of(stuck).send(new TextMessage("one"));
        SerialSender.of(healthy).send(new TextMessage("two"));

        assertThat(arrived.await(1, TimeUnit.SECONDS)).isTrue();
    }

    @Test
    void framesToOneSocketGoOutInOrder() throws Exception {
        var socket = session();
        List<String> sent = new CopyOnWriteArrayList<>();
        doAnswer(call -> {
                    sent.add(((TextMessage) call.getArgument(0)).getPayload());
                    return null;
                })
                .when(socket)
                .sendMessage(any());

        var sender = SerialSender.of(socket);
        for (int i = 0; i < 200; i++) {
            sender.send(new TextMessage("m" + i));
        }

        verify(socket, timeout(2_000).times(200)).sendMessage(any());
        assertThat(sent)
                .containsExactlyElementsOf(java.util.stream.IntStream.range(0, 200)
                        .mapToObj(i -> "m" + i)
                        .toList());
    }

    @Test
    void theSameSocketGetsTheSameSender() {
        var socket = session();

        assertThat(SerialSender.of(socket)).isSameAs(SerialSender.of(socket));
    }

    @Test
    void aSocketThatFallsTooFarBehindIsClosed() throws Exception {
        var stuck = session();
        doAnswer(call -> {
                    unstick.await();
                    return null;
                })
                .when(stuck)
                .sendMessage(any());

        var sender = SerialSender.of(stuck);
        for (int i = 0; i <= SerialSender.MAX_PENDING + 1; i++) {
            sender.send(new TextMessage("m" + i));
        }

        verify(stuck, timeout(2_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
    }

    @Test
    void aFailedWriteClosesTheSocket() throws Exception {
        var broken = session();
        doAnswer(call -> {
                    throw new java.io.IOException("broken pipe");
                })
                .when(broken)
                .sendMessage(any());

        SerialSender.of(broken).send(new TextMessage("one"));

        verify(broken, timeout(2_000)).close(CloseStatus.SESSION_NOT_RELIABLE);
    }

    private static WebSocketSession session() {
        var session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new ConcurrentHashMap<>();
        when(session.getAttributes()).thenReturn(attributes);
        return session;
    }
}
