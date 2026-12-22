package ma.hdra.gateway.adapter.ws;

import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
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
 * {@code targetSeq}. Story 6.3: a payload that carries a {@code traceparent} is pushed inside {@link #PUSH_OBSERVATION},
 * a child of the span that published it on the sending node; one without is pushed untraced.
 */
@Component
class LocalPush {

    private static final Logger log = LoggerFactory.getLogger(LocalPush.class);

    /** {@code MessageType.DELETE}: the domain enum is the messaging module's own, the event carries its name. */
    private static final String DELETE = "DELETE";

    /** Story 6.3: the push of one payload, untagged (the payload holds ids and ciphertext only). */
    static final String PUSH_OBSERVATION = "ws.push";

    private final SessionRegistry sessions;
    private final MessageBodies bodies;
    private final FrameCodec codec;
    private final ObservationRegistry observations;

    LocalPush(SessionRegistry sessions, MessageBodies bodies, FrameCodec codec, ObservationRegistry observations) {
        this.sessions = sessions;
        this.bodies = bodies;
        this.codec = codec;
        this.observations = observations;
    }

    void push(NodePayload payload) {
        if (payload.traceparent() == null) {
            deliver(payload);
            return;
        }
        // The tracing handler reads the parent from the carrier: only the traceparent, nothing else of the payload.
        var context = new ReceiverContext<NodePayload>(
                (carrier, key) -> TraceParents.TRACEPARENT.equals(key) ? carrier.traceparent() : null);
        context.setCarrier(payload);
        Observation.createNotStarted(PUSH_OBSERVATION, () -> context, observations)
                .observe(() -> deliver(payload));
    }

    private void deliver(NodePayload payload) {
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
