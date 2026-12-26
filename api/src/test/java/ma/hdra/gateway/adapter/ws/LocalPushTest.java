package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import jakarta.validation.Validation;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.MessageBodies;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.ReadCursors;
import ma.hdra.receipts.ReceiptAdvanced;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

/**
 * The last hop (story 2.1); story 4.4: a DELETE event has no body to open and still reaches every target. Story 6.3:
 * a traced payload is pushed inside {@code ws.push}, continuing the sender's trace.
 */
class LocalPushTest {

    static final String CONVERSATION = "65a1b2c3d4e5f6a7b8c9d0e1";

    final MockClock clock = new MockClock();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    final SessionRegistry sessions = new SessionRegistry(meters);
    final MessageBodies bodies = mock(MessageBodies.class);
    final TestTracing tracing = new TestTracing();
    final LocalPush push = new LocalPush(
            sessions,
            bodies,
            new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator()),
            tracing.observations,
            meters);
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
        assertThat(deliveryLatency().count())
                .as("a delete is a message payload")
                .isEqualTo(1);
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

    @Test
    void aChangedGroupIsPushedAsItsIdAlone() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);

        push.push(NodePayload.conversation(
                List.of(new NodePayload.Target("youssef", "web")), new NodePayload.Changed(CONVERSATION)));

        assertThat(json.readTree(sent(peer)))
                .isEqualTo(json.readTree("{\"type\":\"conversation\",\"conversationId\":\"" + CONVERSATION + "\"}"));
        assertThat(deliveryLatency().count()).isZero();
    }

    // ---- story 6.3: the push continues the payload's trace ----

    static final String TRACE_ID = "0af7651916cd43dd8448eb211c80319c";
    static final String PARENT_SPAN_ID = "b7ad6b7169203331";

    @Test
    void aTracedPayloadIsPushedInsideAWsPushSpanOfThatTrace() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);
        var body = new byte[] {1, 2, 3};
        var during = new io.micrometer.observation.Observation[1];
        when(bodies.open(CONVERSATION, body, 1)).thenAnswer(call -> {
            during[0] = tracing.observations.getCurrentObservation();
            return Optional.of("salam");
        });

        push.push(textTo("youssef", "web", body).traced("00-" + TRACE_ID + "-" + PARENT_SPAN_ID + "-01"));

        assertThat(json.readTree(sent(peer)).get("body").asString()).isEqualTo("salam");
        assertThat(during[0].getContext().getName()).isEqualTo(LocalPush.PUSH_OBSERVATION);
        assertThat(tracing.spans.getFinishedSpanItems()).singleElement().satisfies(span -> {
            assertThat(span.getName()).isEqualTo("ws.push");
            assertThat(span.getTraceId()).isEqualTo(TRACE_ID);
            assertThat(span.getParentSpanId()).isEqualTo(PARENT_SPAN_ID);
            assertThat(span.getKind()).isEqualTo(io.opentelemetry.api.trace.SpanKind.CONSUMER);
            assertThat(span.getAttributes().toString()).doesNotContain("youssef", "amina", CONVERSATION, "salam");
        });
    }

    @Test
    void anUntracedPayloadIsPushedWithoutASpan() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(textTo("youssef", "web", body));

        assertThat(json.readTree(sent(peer)).get("body").asString()).isEqualTo("salam");
        assertThat(tracing.spans.getFinishedSpanItems()).isEmpty();
    }

    /** The traceparent comes from another node's payload: a malformed one starts a new trace, never stops the push. */
    @Test
    void aMalformedTraceparentStillPushes() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(textTo("youssef", "web", body).traced("00-zz-not-a-trace-01"));

        assertThat(json.readTree(sent(peer)).get("body").asString()).isEqualTo("salam");
    }

    // ---- story 6.3: msg.delivery.latency ----

    @Test
    void aPushedMessageRecordsTheTimeSinceItWasStoredOncePerPayload() {
        sessions.register("amina", "laptop", socket());
        sessions.register("youssef", "web", socket());
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(NodePayload.message(
                List.of(new NodePayload.Target("amina", "laptop"), new NodePayload.Target("youssef", "web")),
                stored(body, now().minusMillis(300))));

        assertThat(deliveryLatency().count()).isEqualTo(1);
        assertThat(deliveryLatency().totalTime(TimeUnit.MILLISECONDS)).isEqualTo(300);
        assertThat(deliveryLatency().getId().getTags()).isEmpty();
        assertThat(deliveryLatency().takeSnapshot().histogramCounts())
                .as("the 500 ms p99 target is a bucket bound")
                .hasSizeLessThanOrEqualTo(10)
                .anyMatch(bucket -> bucket.bucket(TimeUnit.MILLISECONDS) == 500);
    }

    /** The storing node's clock may run ahead of this one's. */
    @Test
    void aMessageStoredInThisNodesFutureCountsAsZero() {
        sessions.register("youssef", "web", socket());
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(NodePayload.message(
                List.of(new NodePayload.Target("youssef", "web")), stored(body, now().plusMillis(40))));

        assertThat(deliveryLatency().count()).isEqualTo(1);
        assertThat(deliveryLatency().totalTime(TimeUnit.MILLISECONDS)).isZero();
    }

    @Test
    void aPayloadThatReachesNoSocketHereRecordsNothing() throws Exception {
        var closing = socket();
        sessions.register("salma", "web", closing);
        doThrow(new IOException("broken pipe")).when(closing).sendMessage(any());
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(textTo("youssef", "web", body));
        assertThat(deliveryLatency().count()).as("the device left").isZero();

        SerialSender.of(closing).send(new TextMessage("fails, so the sender closes the socket"));
        verify(closing, timeout(2_000)).close(any());
        push.push(textTo("salma", "web", body));
        assertThat(deliveryLatency().count()).as("its socket is closing").isZero();
    }

    /** The unreachable target comes last: it must not undo the one that was reached. */
    @Test
    void aPayloadThatReachesOnlySomeOfItsTargetsIsRecorded() throws Exception {
        var closing = socket();
        sessions.register("youssef", "web", socket());
        sessions.register("salma", "web", closing);
        doThrow(new IOException("broken pipe")).when(closing).sendMessage(any());
        SerialSender.of(closing).send(new TextMessage("fails, so the sender closes the socket"));
        verify(closing, timeout(2_000)).close(any());
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.of("salam"));

        push.push(NodePayload.message(
                List.of(new NodePayload.Target("youssef", "web"), new NodePayload.Target("salma", "web")),
                stored(body, now())));

        assertThat(deliveryLatency().count()).isEqualTo(1);
    }

    @Test
    void typingReceiptsAndUnreadableBodiesRecordNothing() throws Exception {
        var peer = socket();
        sessions.register("youssef", "web", peer);
        var target = List.of(new NodePayload.Target("youssef", "web"));
        var body = new byte[] {1, 2, 3};
        when(bodies.open(CONVERSATION, body, 1)).thenReturn(Optional.empty());

        push.push(NodePayload.message(target, stored(body, now())));
        push.push(NodePayload.typing(target, new NodePayload.Typing(CONVERSATION, "amina")));
        push.push(NodePayload.receipt(
                target, new ReceiptAdvanced(CONVERSATION, "amina", "phone", 4, ReadCursors.Kind.READ)));

        verify(peer, timeout(2_000).times(2)).sendMessage(any());
        assertThat(deliveryLatency().count()).isZero();
    }

    private Timer deliveryLatency() {
        return meters.get("msg.delivery.latency").timer();
    }

    private Instant now() {
        return Instant.ofEpochMilli(clock.wallTime());
    }

    private static MessageStored stored(byte[] body, Instant createdAt) {
        return new MessageStored(CONVERSATION, 4, "amina", "phone", "m-4", "TEXT", body, 1, createdAt);
    }

    private static NodePayload textTo(String userId, String deviceId, byte[] body) {
        return NodePayload.message(
                List.of(new NodePayload.Target(userId, deviceId)),
                new MessageStored(CONVERSATION, 4, "amina", "phone", "m-4", "TEXT", body, 1, Instant.EPOCH));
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
