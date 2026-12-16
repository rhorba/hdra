package ma.hdra.gateway.adapter.ws;

import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.MessageBodies;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;

/**
 * The last hop: this node's share of a delivery becomes {@code msg}, {@code receipt} or {@code typing} frames on its own sockets.
 * A message body is opened here, once, in memory only (ADR-4). A body that does not open is skipped; the client finds
 * the seq gap and syncs. Story 4.4: a DELETE event has no body to open; it goes out with an empty one and its
 * {@code targetSeq}.
 */
@Component
class LocalPush {

    private static final Logger log = LoggerFactory.getLogger(LocalPush.class);

    /** {@code MessageType.DELETE}: the domain enum is the messaging module's own, the event carries its name. */
    private static final String DELETE = "DELETE";

    private final SessionRegistry sessions;
    private final MessageBodies bodies;
    private final FrameCodec codec;

    LocalPush(SessionRegistry sessions, MessageBodies bodies, FrameCodec codec) {
        this.sessions = sessions;
        this.bodies = bodies;
        this.codec = codec;
    }

    void push(NodePayload payload) {
        if (payload.typing() != null) {
            var typing = payload.typing();
            send(
                    payload.targets(),
                    new TextMessage(codec.encode(new ServerFrame.Typing(typing.conversationId(), typing.userId()))));
            return;
        }
        if (payload.receipt() != null) {
            var receipt = payload.receipt();
            send(
                    payload.targets(),
                    new TextMessage(codec.encode(new ServerFrame.Receipt(
                            receipt.conversationId(),
                            receipt.userId(),
                            receipt.upToSeq(),
                            receipt.kind().name()))));
            return;
        }
        var event = payload.event();
        var body = DELETE.equals(event.messageType())
                ? Optional.of("")
                : bodies.open(event.conversationId(), event.bodyEnc(), event.keyVersion());
        if (body.isEmpty()) {
            log.warn(
                    "push skipped, unreadable body: conversationId={} seq={} keyVersion={}",
                    event.conversationId(),
                    event.seq(),
                    event.keyVersion());
            return;
        }
        var frame = new TextMessage(codec.encode(new ServerFrame.Msg(
                event.conversationId(),
                event.seq(),
                event.senderId(),
                event.clientMsgId(),
                event.messageType(),
                body.get(),
                event.createdAt().toEpochMilli(),
                event.media(),
                event.targetSeq())));
        send(payload.targets(), frame);
    }

    /** Each socket writes on its own serial sender: a stuck client must not stall the node channel (review 2.1). */
    private void send(List<NodePayload.Target> targets, TextMessage frame) {
        for (var target : targets) {
            sessions.session(target.userId(), target.deviceId())
                    .ifPresent(socket -> SerialSender.of(socket).send(frame));
        }
    }
}
