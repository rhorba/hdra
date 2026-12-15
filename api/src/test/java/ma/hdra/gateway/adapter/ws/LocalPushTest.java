package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.validation.Validation;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import ma.hdra.messaging.MessageBodies;
import ma.hdra.messaging.MessageStored;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

/** The last hop (story 2.1); story 4.4: a DELETE event has no body to open and still reaches every target. */
class LocalPushTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";

    final SessionRegistry sessions = new SessionRegistry();
    final MessageBodies bodies = mock(MessageBodies.class);
    final LocalPush push = new LocalPush(
            sessions,
            bodies,
            new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator()));
    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aDeleteEventIsPushedWithItsTargetAndAnEmptyBodyWithoutOpeningAnything() throws Exception {
        var phone = socket();
        var laptop = socket();
        var peer = socket();
        sessions.register("amina", "phone", phone);
        sessions.register("amina", "laptop", laptop);
        sessions.register("youssef", "web", peer);
        var event = new MessageStored(
                CONVERSATION, 8, "amina", null, "delete:5", "DELETE", null, 0, Instant.EPOCH, null, 5L);

        push.push(NodePayload.message(
                List.of(
                        new NodePayload.Target("amina", "phone"),
                        new NodePayload.Target("amina", "laptop"),
                        new NodePayload.Target("youssef", "web")),
                event));

        for (var socket : List.of(phone, laptop, peer)) {
            var frame = json.readTree(sent(socket));
            assertThat(frame.get("type").asString()).isEqualTo("msg");
            assertThat(frame.get("messageType").asString()).isEqualTo("DELETE");
            assertThat(frame.get("seq").asLong()).isEqualTo(8);
            assertThat(frame.get("targetSeq").asLong()).isEqualTo(5);
            assertThat(frame.get("body").asString()).isEmpty();
            assertThat(frame.has("media")).isFalse();
        }
        verify(bodies, never()).open(any(), any(), anyInt());
    }

    @Test
    void aTextMessageIsOpenedAndCarriesNoTargetSeq() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(NodePayload.message(
                List.of(new NodePayload.Target("youssef", "web")),
                new MessageStored(CONVERSATION, 4, "amina", "phone", "m-4", "TEXT", body, 1, Instant.EPOCH)));

        var frame = json.readTree(sent(peer));
        assertThat(frame.get("body").asString()).isEqualTo("salam");
        assertThat(frame.has("targetSeq")).isFalse();
    }

    private static String sent(WebSocketSession socket) throws Exception {
        var captor = ArgumentCaptor.forClass(TextMessage.class);
        verify(socket, timeout(2_000)).sendMessage(captor.capture());
        return captor.getValue().getPayload();
    }

    private static WebSocketSession socket() {
        var session = mock(WebSocketSession.class);
        Map<String, Object> attributes = new ConcurrentHashMap<>();
        when(session.getAttributes()).thenReturn(attributes);
        when(session.isOpen()).thenReturn(true);
        return session;
    }
}
