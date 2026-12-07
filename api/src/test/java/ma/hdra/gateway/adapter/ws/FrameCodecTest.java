package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import ma.hdra.gateway.adapter.ws.FrameCodec.FrameRejected;
import ma.hdra.gateway.adapter.ws.FrameCodec.Reason;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ADR-2 frame protocol: parsing, validation and the 16 KB cap (security doc §1). */
class FrameCodecTest {

    final FrameCodec codec =
            new FrameCodec(Validation.buildDefaultValidatorFactory().getValidator());

    @Test
    void decodesAuthFrame() {
        var frame = codec.decode("{\"type\":\"auth\",\"accessToken\":\"t0k\",\"deviceId\":\"web-1\"}");

        assertThat(frame).isEqualTo(new ClientFrame.Auth("t0k", "web-1"));
    }

    @Test
    void decodesPingFrame() {
        assertThat(codec.decode("{\"type\":\"ping\"}")).isEqualTo(new ClientFrame.Ping());
    }

    @Test
    void decodesSendFrame() {
        var frame = codec.decode("{\"type\":\"send\",\"clientMsgId\":\"m-1\","
                + "\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"TEXT\",\"body\":\"hi\"}");

        assertThat(frame).isEqualTo(new ClientFrame.Send("m-1", "65f1a2b3c4d5e6f708192a3b", "TEXT", "hi"));
        assertThat(frame.toString()).doesNotContain("hi\"").doesNotContain("body");
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"type\":\"send\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"TEXT\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"messageType\":\"TEXT\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"IMAGE\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"TEXT\",\"body\":\" \"}"
            })
    void rejectsSendFramesThatFailValidation(String text) {
        assertRejected(text, Reason.INVALID);
    }

    @Test
    void enforcesTheClientMsgIdAndBodyLimits() {
        var conversationId = "65f1a2b3c4d5e6f708192a3b";

        assertRejected(sendFrame("m".repeat(65), conversationId, "x"), Reason.INVALID);
        assertRejected(sendFrame("m", conversationId, "x".repeat(4_001)), Reason.INVALID);
        assertThat(codec.decode(sendFrame("m".repeat(64), conversationId, "x".repeat(4_000))))
                .isInstanceOf(ClientFrame.Send.class);
    }

    @Test
    void leavesConversationIdShapeToTheServiceSoMalformedLooksLikeUnknown() {
        assertThat(codec.decode(sendFrame("m", "nope", "x"))).isInstanceOf(ClientFrame.Send.class);
        assertThat(codec.decode(sendFrame("m", "z".repeat(200), "x"))).isInstanceOf(ClientFrame.Send.class);
    }

    private static String sendFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }

    @Test
    void decodesReceiptFrame() {
        var frame = codec.decode("{\"type\":\"receipt\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\","
                + "\"upToSeq\":42,\"kind\":\"READ\"}");

        assertThat(frame).isEqualTo(new ClientFrame.Receipt("65f1a2b3c4d5e6f708192a3b", 42L, "READ"));
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"type\":\"receipt\",\"upToSeq\":1,\"kind\":\"READ\"}",
                "{\"type\":\"receipt\",\"conversationId\":\"c\",\"kind\":\"READ\"}",
                "{\"type\":\"receipt\",\"conversationId\":\"c\",\"upToSeq\":0,\"kind\":\"READ\"}",
                "{\"type\":\"receipt\",\"conversationId\":\"c\",\"upToSeq\":-5,\"kind\":\"DELIVERED\"}",
                "{\"type\":\"receipt\",\"conversationId\":\"c\",\"upToSeq\":1,\"kind\":\"SEEN\"}",
                "{\"type\":\"receipt\",\"conversationId\":\"c\",\"upToSeq\":1}"
            })
    void rejectsReceiptFramesThatFailValidation(String text) {
        assertRejected(text, Reason.INVALID);
    }

    @Test
    void decodesTypingFrame() {
        assertThat(codec.decode("{\"type\":\"typing\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\"}"))
                .isEqualTo(new ClientFrame.Typing("65f1a2b3c4d5e6f708192a3b"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"typing\"}", "{\"type\":\"typing\",\"conversationId\":\" \"}"})
    void rejectsTypingFramesThatFailValidation(String text) {
        assertRejected(text, Reason.INVALID);
    }

    @Test
    void encodesAnAckWithEpochMillis() {
        assertThat(codec.encode(new ServerFrame.Ack("m-1", 7, 1_700_000_000_000L)))
                .contains("\"type\":\"ack\"", "\"clientMsgId\":\"m-1\"", "\"seq\":7", "\"serverTs\":1700000000000");
    }

    @Test
    void ignoresUnknownFieldsSoNewerClientsStillTalkToOlderNodes() {
        assertThat(codec.decode("{\"type\":\"ping\",\"sentAt\":123}")).isEqualTo(new ClientFrame.Ping());
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "not json", "{\"type\":\"ping\"", "null", "[]"})
    void rejectsMalformedText(String text) {
        assertRejected(text, Reason.MALFORMED);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"type\":\"launch\"}", "{\"accessToken\":\"t\",\"deviceId\":\"d\"}"})
    void rejectsUnknownOrMissingType(String text) {
        assertRejected(text, Reason.UNKNOWN_TYPE);
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"type\":\"auth\",\"deviceId\":\"web-1\"}",
                "{\"type\":\"auth\",\"accessToken\":\" \",\"deviceId\":\"web-1\"}",
                "{\"type\":\"auth\",\"accessToken\":\"t\"}",
                "{\"type\":\"auth\",\"accessToken\":\"t\",\"deviceId\":\"bad id!\"}"
            })
    void rejectsFramesThatFailValidation(String text) {
        assertRejected(text, Reason.INVALID);
    }

    @Test
    void rejectsFramesOverSixteenKilobytes() {
        var padding = "x".repeat(FrameCodec.MAX_FRAME_BYTES);

        assertRejected("{\"type\":\"ping\",\"pad\":\"" + padding + "\"}", Reason.TOO_LARGE);
    }

    @Test
    void countsBytesNotCharsAgainstTheCap() {
        // 'ض' is two bytes in UTF-8: 9 000 of them are under 16 384 chars but over 16 384 bytes.
        assertRejected("{\"type\":\"ping\",\"pad\":\"" + "ض".repeat(9_000) + "\"}", Reason.TOO_LARGE);
    }

    @Test
    void encodesServerFramesWithTheirType() {
        assertThat(codec.encode(new ServerFrame.Authenticated("u-1")))
                .isEqualTo("{\"type\":\"authenticated\",\"userId\":\"u-1\"}");
        assertThat(codec.encode(new ServerFrame.Pong())).isEqualTo("{\"type\":\"pong\"}");
        assertThat(codec.encode(ServerFrame.Error.of(Reason.INVALID)))
                .isEqualTo("{\"type\":\"error\",\"code\":\"INVALID\"}");
    }

    private void assertRejected(String text, Reason reason) {
        assertThatThrownBy(() -> codec.decode(text))
                .isInstanceOfSatisfying(
                        FrameRejected.class, e -> assertThat(e.reason()).isEqualTo(reason));
    }
}
