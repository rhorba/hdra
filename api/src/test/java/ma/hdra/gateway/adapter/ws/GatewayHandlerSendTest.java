package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.validation.Validation;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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

/** Story 4.1: how {@code send} frames reach {@link MessageSender}, and every answer that carries the clientMsgId. */
class GatewayHandlerSendTest {

    static final String CONVERSATION = "65f1a2b3c4d5e6f708192a3b";
    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";

    final MessageSender sender = mock(MessageSender.class);
    final SendRateLimiter rateLimiter = mock(SendRateLimiter.class);
    final WebSocketSession session = mock(WebSocketSession.class);
    final RouteTable routes = mock(RouteTable.class);
    GatewayHandler handler;

    @BeforeEach
    void authenticatedSocket() throws Exception {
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
                        Duration.ofSeconds(1)));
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
