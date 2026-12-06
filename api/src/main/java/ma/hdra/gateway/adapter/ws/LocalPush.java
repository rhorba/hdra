package ma.hdra.gateway.adapter.ws;

import java.io.IOException;
import ma.hdra.messaging.MessageBodies;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.handler.SessionLimitExceededException;

/**
 * The last hop: this node's share of a delivery becomes {@code msg} frames on its own sockets. The body is opened
 * here, once, in memory only (ADR-4). A body that does not open is skipped; the client finds the seq gap and syncs.
 */
@Component
class LocalPush {

    private static final Logger log = LoggerFactory.getLogger(LocalPush.class);

    private final SessionRegistry sessions;
    private final MessageBodies bodies;
    private final FrameCodec codec;

    LocalPush(SessionRegistry sessions, MessageBodies bodies, FrameCodec codec) {
        this.sessions = sessions;
        this.bodies = bodies;
        this.codec = codec;
    }

    void push(NodePayload payload) {
        var event = payload.event();
        var body = bodies.open(event.conversationId(), event.bodyEnc(), event.keyVersion());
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
                event.createdAt().toEpochMilli())));
        for (var target : payload.targets()) {
            sessions.session(target.userId(), target.deviceId()).ifPresent(socket -> {
                try {
                    socket.sendMessage(frame);
                } catch (IOException | IllegalStateException | SessionLimitExceededException e) {
                    log.debug("push failed: {}", e.getClass().getSimpleName());
                    try {
                        socket.close(CloseStatus.SESSION_NOT_RELIABLE);
                    } catch (IOException closeFailed) {
                        log.debug("close failed: {}", closeFailed.getClass().getSimpleName());
                    }
                }
            });
        }
    }
}
