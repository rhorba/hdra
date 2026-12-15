package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.validation.Validation;
import java.util.Optional;
import ma.hdra.gateway.adapter.ws.FrameCodec.FrameRejected;
import ma.hdra.gateway.adapter.ws.FrameCodec.Reason;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageStored;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** ADR-2 frame protocol: parsing, validation and the 16 KB cap (security doc §1). */
class FrameCodecTest {

    static final String MEDIA_ID = "0b6e9a52-4f0e-4f7e-9a51-1b2c3d4e5f60";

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

        assertThat(frame)
                .isEqualTo(new ClientFrame.Send("m-1", "65f1a2b3c4d5e6f708192a3b", "TEXT", "hi", null, null, null));
        assertThat(frame.toString()).doesNotContain("hi\"").doesNotContain("body");
        assertThat(((ClientFrame.Send) frame).content()).contains(new Content.Text("hi"));
    }

    @Test
    void decodesAnImageSendFrame() {
        var frame = (ClientFrame.Send) codec.decode("{\"type\":\"send\",\"clientMsgId\":\"m-1\","
                + "\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"IMAGE\","
                + "\"mediaId\":\"" + MEDIA_ID + "\",\"w\":640,\"h\":480}");

        assertThat(frame.content()).contains(new Content.Image(MEDIA_ID, 640, 480));
    }

    @Test
    void anImageMayCarryAnEmptyBodyButNoText() {
        assertThat(send("IMAGE", "\"\"", "\"" + MEDIA_ID + "\"", 1, 1).content())
                .contains(new Content.Image(MEDIA_ID, 1, 1));
        assertThat(send("IMAGE", "\"x\"", "\"" + MEDIA_ID + "\"", 1, 1).content())
                .isEmpty();
    }

    @Test
    void fieldsThatDoNotFitTheMessageTypeHaveNoContent() {
        var mediaId = "\"" + MEDIA_ID + "\"";
        // An image without its id or a dimension; a text with any media field.
        for (var frame : java.util.List.of(
                send("IMAGE", null, null, 1, 1),
                send("IMAGE", null, mediaId, null, 1),
                send("IMAGE", null, mediaId, 1, null),
                send("TEXT", "\"hi\"", mediaId, null, null),
                send("TEXT", "\"hi\"", null, 1, null),
                send("TEXT", "\"hi\"", null, null, 1))) {
            assertThat(frame.content()).as("%s", frame).isEqualTo(Optional.empty());
        }
    }

    @Test
    void shapesWithinAFittingFrameAreLeftToTheServiceSoTheErrorCarriesTheClientMsgId() {
        // Blank text, a malformed media id and an out-of-range size all decode; the send service answers INVALID.
        assertThat(send("TEXT", "\" \"", null, null, null).content()).contains(new Content.Text(" "));
        assertThat(send("TEXT", null, null, null, null).content()).contains(new Content.Text(null));
        assertThat(send("IMAGE", null, "\"nope\"", 0, 99_999).content()).contains(new Content.Image("nope", 0, 99_999));
    }

    @Test
    void encodesAMsgWithMediaAndOmitsItForText() {
        var text = new ServerFrame.Msg("c", 1, "u", "m", "TEXT", "hi", 5, null, null);
        var image = new ServerFrame.Msg(
                "c", 2, "u", "m", "IMAGE", "", 5, new MessageStored.Media(MEDIA_ID, "image/png", 2048, 640, 480), null);

        assertThat(codec.encode(text)).doesNotContain("media").doesNotContain("targetSeq");
        assertThat(codec.encode(image))
                .contains("\"body\":\"\"")
                .contains("\"media\":{\"id\":\"" + MEDIA_ID
                        + "\",\"mime\":\"image/png\",\"size\":2048,\"w\":640,\"h\":480}");
    }

    @Test
    void encodesADeleteEventWithItsTargetAndAnEmptyBody() {
        var delete = new ServerFrame.Msg("c", 8, "u", "delete:5", "DELETE", "", 5, null, 5L);

        assertThat(codec.encode(delete))
                .contains("\"messageType\":\"DELETE\"")
                .contains("\"targetSeq\":5")
                .contains("\"body\":\"\"")
                .doesNotContain("media");
    }

    private ClientFrame.Send send(String messageType, String body, String mediaId, Integer w, Integer h) {
        var json = new StringBuilder("{\"type\":\"send\",\"clientMsgId\":\"m\",")
                .append("\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"")
                .append(messageType)
                .append('"');
        if (body != null) {
            json.append(",\"body\":").append(body);
        }
        if (mediaId != null) {
            json.append(",\"mediaId\":").append(mediaId);
        }
        if (w != null) {
            json.append(",\"w\":").append(w);
        }
        if (h != null) {
            json.append(",\"h\":").append(h);
        }
        return (ClientFrame.Send) codec.decode(json.append('}').toString());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "{\"type\":\"send\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"TEXT\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"messageType\":\"TEXT\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"messageType\":\"VIDEO\",\"body\":\"x\"}",
                "{\"type\":\"send\",\"clientMsgId\":\"m\",\"conversationId\":\"65f1a2b3c4d5e6f708192a3b\",\"body\":\"x\"}"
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
