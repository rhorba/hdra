package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationHandler;
import io.micrometer.observation.ObservationRegistry;
import jakarta.validation.Validation;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.receipts.ReceiptRecorder;
import ma.hdra.users.UserDirectory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketMessage;
import org.springframework.web.socket.WebSocketSession;

/**
 * Story 4.1: how {@code send} frames reach {@link MessageSender}, and every answer that carries the clientMsgId. Story
 * 6.3: each send is one {@code ws.send} observation, tagged with its outcome only.
 */
class GatewayHandlerSendTest {

    static final String CONVERSATION = "65f1a2b3c4d5e6f708192a3b";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";

    final MessageSender sender = mock(MessageSender.class);
    final SendRateLimiter rateLimiter = mock(SendRateLimiter.class);
    final WebSocketSession session = mock(WebSocketSession.class);
    final RouteTable routes = mock(RouteTable.class);
    final ObservationRegistry observations = ObservationRegistry.create();
    final MockClock clock = new MockClock();
    final SimpleMeterRegistry meters = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    /** Every observation that stopped, in order. */
    final List<Observation.Context> stopped = new CopyOnWriteArrayList<>();

    GatewayHandler handler;

    @BeforeEach
    void authenticatedSocket() throws Exception {
        observations.observationConfig().observationHandler(new ObservationHandler<>() {
            @Override
            public boolean supportsContext(Observation.Context context) {
                return true;
            }

            @Override
            public void onStop(Observation.Context context) {
                stopped.add(context);
            }
        });
        var jwtDecoder = mock(JwtDecoder.class);
        var now = Instant.now();
        when(jwtDecoder.decode("t0k"))
                .thenReturn(Jwt.withTokenValue("t0k")
                        .header("alg", "none")
                        .subject("amina")
                        .issuedAt(now)
                        .expiresAt(now.plus(Duration.ofHours(1)))
                        .build());
        when(rateLimiter.tryAcquire("amina")).thenReturn(true);
        when(session.getId()).thenReturn("s-1");
        when(session.isOpen()).thenReturn(true);
        when(routes.claim("amina", "phone")).thenReturn(true);
        handler = new GatewayHandler(
                new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator()),
                mock(SessionRegistry.class),
                jwtDecoder,
                sender,
                mock(ReceiptRecorder.class),
                mock(TypingRelay.class),
                rateLimiter,
                routes,
                mock(UserDirectory.class),
                new GatewayProperties(
                        List.of(),
                        Duration.ofSeconds(5),
                        Duration.ofSeconds(60),
                        Duration.ofSeconds(60),
                        5,
                        Duration.ofSeconds(1)),
                observations,
                meters);
        handler.afterConnectionEstablished(session);
        handler.handleTextMessage(
                session, new TextMessage("{\"type\":\"auth\",\"accessToken\":\"t0k\",\"deviceId\":\"phone\"}"));
        assertThat(lastFrame()).contains("\"authenticated\"");
    }

    @AfterEach
    void stopTimers() {
        handler.destroy();
    }

    @Test
    void anImageFrameReachesTheSenderAsImageContentFromTheSessionsUser() throws Exception {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenReturn(new MessageSender.Result.Ack(3, Instant.ofEpochMilli(77)));

        handler.handleTextMessage(session, image("m-1", "\"mediaId\":\"" + MEDIA_ID + "\",\"w\":640,\"h\":480"));

        verify(sender).send("amina", "phone", CONVERSATION, "m-1", new Content.Image(MEDIA_ID, 640, 480));
        assertThat(lastFrame()).isEqualTo("{\"type\":\"ack\",\"clientMsgId\":\"m-1\",\"seq\":3,\"serverTs\":77}");
    }

    @Test
    void fieldsThatDoNotFitTheTypeAreInvalidForThatMessage() throws Exception {
        for (var frame : List.of(
                image("m-1", "\"mediaId\":\"" + MEDIA_ID + "\",\"w\":1,\"h\":1,\"body\":\"caption\""),
                image("m-1", "\"w\":1,\"h\":1"),
                new TextMessage("{\"type\":\"send\",\"clientMsgId\":\"m-1\",\"conversationId\":\"" + CONVERSATION
                        + "\",\"messageType\":\"TEXT\",\"body\":\"hi\",\"mediaId\":\"" + MEDIA_ID + "\"}"))) {
            handler.handleTextMessage(session, frame);

            assertThat(lastFrame()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"m-1\",\"code\":\"INVALID\"}");
        }
        verify(sender, never()).send(anyString(), anyString(), anyString(), anyString(), any(Content.class));
    }

    @Test
    void imageSendsAreRateLimitedToo() throws Exception {
        when(rateLimiter.tryAcquire("amina")).thenReturn(false);

        handler.handleTextMessage(session, image("m-1", "\"mediaId\":\"" + MEDIA_ID + "\",\"w\":1,\"h\":1"));

        assertThat(lastFrame()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"m-1\",\"code\":\"RATE_LIMITED\"}");
        verify(sender, never()).send(anyString(), anyString(), anyString(), anyString(), any(Content.class));
    }

    @Test
    void aStoreFailureWhileSendingAnImageAnswersUnavailable() throws Exception {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenThrow(new IllegalStateException("store down"));

        handler.handleTextMessage(session, image("m-1", "\"mediaId\":\"" + MEDIA_ID + "\",\"w\":1,\"h\":1"));

        assertThat(lastFrame()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"m-1\",\"code\":\"UNAVAILABLE\"}");
    }

    @Test
    void aTextFrameStillReachesTheSenderAsText() throws Exception {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenReturn(new MessageSender.Result.Rejected(MessageSender.Reason.INVALID));

        handler.handleTextMessage(
                session,
                new TextMessage("{\"type\":\"send\",\"clientMsgId\":\"m-2\",\"conversationId\":\"" + CONVERSATION
                        + "\",\"messageType\":\"TEXT\",\"body\":\" \"}"));

        verify(sender).send(eq("amina"), eq("phone"), eq(CONVERSATION), eq("m-2"), eq(new Content.Text(" ")));
        assertThat(lastFrame()).isEqualTo("{\"type\":\"error\",\"clientMsgId\":\"m-2\",\"code\":\"INVALID\"}");
    }

    // ---- story 6.3: tracing ----

    @Test
    void aSendRunsInsideOneWsSendObservationTaggedWithItsOutcomeOnly() throws Exception {
        var during = new Observation[1];
        when(sender.send(any(), any(), any(), any(), any(Content.class))).thenAnswer(call -> {
            during[0] = observations.getCurrentObservation();
            return new MessageSender.Result.Ack(3, Instant.ofEpochMilli(77));
        });

        handler.handleTextMessage(session, text("m-1", "salam"));

        assertThat(during[0]).isNotNull();
        assertThat(during[0].getContext().getName()).isEqualTo(GatewayHandler.SEND_OBSERVATION);
        assertThat(stopped).singleElement().satisfies(context -> {
            assertThat(context.getName()).isEqualTo("ws.send");
            assertThat(context.getLowCardinalityKeyValue("outcome").getValue()).isEqualTo("ack");
        });
        assertNoIdsOrContent();
    }

    @Test
    void everyOtherAnswerIsItsOwnOutcome() throws Exception {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenReturn(new MessageSender.Result.Rejected(MessageSender.Reason.NOT_MEMBER))
                .thenThrow(new IllegalStateException("store down"));

        handler.handleTextMessage(session, text("m-1", "salam"));
        handler.handleTextMessage(session, text("m-2", "salam"));
        handler.handleTextMessage(session, image("m-3", "\"w\":1,\"h\":1"));
        when(rateLimiter.tryAcquire("amina")).thenReturn(false);
        handler.handleTextMessage(session, text("m-4", "salam"));

        assertThat(stopped.stream()
                        .map(c -> c.getLowCardinalityKeyValue("outcome").getValue())
                        .toList())
                .containsExactly("NOT_MEMBER", "UNAVAILABLE", "INVALID", "RATE_LIMITED");
        assertNoIdsOrContent();
    }

    /**
     * A failure the send path does not answer still tags the timer: Prometheus needs the same tag keys on every
     * {@code ws.send} series, or the meter with the missing key is rejected and its errors go uncounted.
     */
    @Test
    void anUnexpectedFailureIsItsOwnOutcome() {
        when(rateLimiter.tryAcquire("amina")).thenThrow(new IllegalStateException("limiter bug"));

        catchThrowable(() -> handler.handleTextMessage(session, text("m-1", "salam")));

        assertThat(stopped).singleElement().satisfies(c -> {
            assertThat(c.getLowCardinalityKeyValue("outcome").getValue()).isEqualTo("ERROR");
            assertThat(c.getError()).isInstanceOf(IllegalStateException.class);
        });
        assertNoIdsOrContent();
    }

    // ---- story 6.3: msg.ack.latency ----

    @Test
    void anAckedSendRecordsTheTimeFromItsFrameToItsAck() {
        when(sender.send(any(), any(), any(), any(), any(Content.class))).thenAnswer(call -> {
            clock.add(Duration.ofMillis(120));
            return new MessageSender.Result.Ack(3, Instant.ofEpochMilli(77));
        });

        handler.handleTextMessage(session, text("m-1", "salam"));

        assertThat(ackLatency().count()).isEqualTo(1);
        assertThat(ackLatency().totalTime(TimeUnit.MILLISECONDS)).isEqualTo(120);
        assertThat(ackLatency().getId().getTags()).isEmpty();
        assertThat(ackLatency().takeSnapshot().histogramCounts())
                .as("the 200 ms p99 target is a bucket bound")
                .hasSizeLessThanOrEqualTo(10)
                .anyMatch(bucket -> bucket.bucket(TimeUnit.MILLISECONDS) == 200);
    }

    @Test
    void sendsThatAreNotAckedRecordNoAckLatency() {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenReturn(new MessageSender.Result.Rejected(MessageSender.Reason.NOT_MEMBER))
                .thenThrow(new IllegalStateException("store down"));

        handler.handleTextMessage(session, text("m-1", "salam"));
        handler.handleTextMessage(session, text("m-2", "salam"));
        handler.handleTextMessage(session, image("m-3", "\"w\":1,\"h\":1"));
        when(rateLimiter.tryAcquire("amina")).thenReturn(false);
        handler.handleTextMessage(session, text("m-4", "salam"));

        assertThat(stopped).hasSize(4);
        assertThat(ackLatency().count()).isZero();
    }

    @Test
    void anAckThatCouldNotBeWrittenRecordsNoAckLatency() throws Exception {
        when(sender.send(any(), any(), any(), any(), any(Content.class)))
                .thenReturn(new MessageSender.Result.Ack(3, Instant.ofEpochMilli(77)));
        doThrow(new IOException("broken pipe")).when(session).sendMessage(any());

        handler.handleTextMessage(session, text("m-1", "salam"));

        assertThat(stopped).hasSize(1);
        assertThat(ackLatency().count()).isZero();
    }

    private Timer ackLatency() {
        return meters.get("msg.ack.latency").timer();
    }

    /** Bodies are ciphertext at rest and ids are personal: neither may reach a span (security doc). */
    private void assertNoIdsOrContent() {
        assertThat(stopped).isNotEmpty();
        for (var context : stopped) {
            assertThat(context.getHighCardinalityKeyValues()).isEmpty();
            assertThat(context.getLowCardinalityKeyValues().stream()
                            .map(kv -> kv.getKey())
                            .toList())
                    .containsExactly("outcome");
            assertThat(context.getContextualName()).isNull();
        }
    }

    private static TextMessage text(String clientMsgId, String body) {
        return new TextMessage("{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\""
                + CONVERSATION + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}");
    }

    private static TextMessage image(String clientMsgId, String fields) {
        return new TextMessage("{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\""
                + CONVERSATION + "\",\"messageType\":\"IMAGE\"," + fields + "}");
    }

    @SuppressWarnings("unchecked")
    private String lastFrame() throws Exception {
        ArgumentCaptor<WebSocketMessage<?>> sent = ArgumentCaptor.forClass(WebSocketMessage.class);
        verify(session, atLeastOnce()).sendMessage(sent.capture());
        return ((TextMessage) sent.getValue()).getPayload();
    }
}
