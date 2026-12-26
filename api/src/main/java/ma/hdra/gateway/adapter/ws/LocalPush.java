package ma.hdra.gateway.adapter.ws;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import io.micrometer.observation.transport.ReceiverContext;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.MessageBodies;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;

/**
 * The last hop: this node's share of a delivery becomes {@code msg}, {@code receipt}, {@code typing} or
 * {@code conversation} frames on its own sockets.
 * A message body is opened here, once, in memory only (ADR-4). A body that does not open is skipped; the client finds
 * the seq gap and syncs. Story 4.4: a DELETE event has no body to open; it goes out with an empty one and its
 * {@code targetSeq}. Story 6.3: a payload that carries a {@code traceparent} is pushed inside {@link #PUSH_OBSERVATION},
 * a child of the span that published it on the sending node; one without is pushed untraced.
 * {@code msg.delivery.latency} times each message that reaches a socket here.
 */
@Component
class LocalPush {

    private static final Logger log = LoggerFactory.getLogger(LocalPush.class);

    /** {@code MessageType.DELETE}: the domain enum is the messaging module's own, the event carries its name. */
    private static final String DELETE = "DELETE";

    /** Story 6.3: the push of one payload, untagged (the payload holds ids and ciphertext only). */
    static final String PUSH_OBSERVATION = "ws.push";

    /** Story 6.3: around the 500 ms p99 target (PRD §2, system design), fine enough for a p95/p99. */
    private static final Duration[] DELIVERY_BUCKETS = {
        Duration.ofMillis(25),
        Duration.ofMillis(50),
        Duration.ofMillis(100),
        Duration.ofMillis(250),
        Duration.ofMillis(500),
        Duration.ofSeconds(1),
        Duration.ofMillis(2_500),
        Duration.ofSeconds(10)
    };

    private final SessionRegistry sessions;
    private final MessageBodies bodies;
    private final FrameCodec codec;
    private final ObservationRegistry observations;
    private final Clock clock;
    private final Timer deliveryLatency;

    LocalPush(
            SessionRegistry sessions,
            MessageBodies bodies,
            FrameCodec codec,
            ObservationRegistry observations,
            MeterRegistry meters) {
        this.sessions = sessions;
        this.bodies = bodies;
        this.codec = codec;
        this.observations = observations;
        this.clock = meters.config().clock();
        this.deliveryLatency = Timer.builder("msg.delivery.latency")
                .description(
                        "From a message's createdAt to handing it to this node's sockets, once per node it reaches")
                .serviceLevelObjectives(DELIVERY_BUCKETS)
                .register(meters);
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
        if (payload.conversation() != null) {
            send(
                    payload.targets(),
                    new TextMessage(codec.encode(
                            new ServerFrame.Conversation(payload.conversation().conversationId()))));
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
        if (send(payload.targets(), frame)) {
            recordLatency(event.createdAt());
        }
    }

    /** {@code createdAt} is the storing node's clock: ahead of this one's, the latency counts as zero. */
    private void recordLatency(Instant createdAt) {
        deliveryLatency.record(Math.max(0, clock.wallTime() - createdAt.toEpochMilli()), TimeUnit.MILLISECONDS);
    }

    /**
     * Each socket writes on its own serial sender: a stuck client must not stall the node channel (review 2.1).
     *
     * @return whether at least one socket here took the frame
     */
    private boolean send(List<NodePayload.Target> targets, TextMessage frame) {
        boolean taken = false;
        for (var target : targets) {
            var socket = sessions.session(target.userId(), target.deviceId());
            if (socket.isPresent()) {
                taken |= SerialSender.of(socket.get()).send(frame);
            }
        }
        return taken;
    }
}
