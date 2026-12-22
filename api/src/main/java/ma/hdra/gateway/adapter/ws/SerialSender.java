package ma.hdra.gateway.adapter.ws;

import java.io.IOException;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.SessionLimitExceededException;

/**
 * One socket's outgoing pushes, in order, written by a virtual thread of its own (story 2.1 review). A blocking write
 * to a half-open client then stalls only that client, not the node channel and every other socket behind it. A socket
 * that falls {@link #MAX_PENDING} frames behind is closed; the client reconnects and syncs.
 */
final class SerialSender {

    static final int MAX_PENDING = 1_000;

    private static final Logger log = LoggerFactory.getLogger(SerialSender.class);
    private static final String ATTRIBUTE = SerialSender.class.getName();

    private final WebSocketSession socket;
    private final ConcurrentLinkedQueue<TextMessage> pending = new ConcurrentLinkedQueue<>();
    private final AtomicInteger size = new AtomicInteger();
    private final AtomicBoolean draining = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();

    private SerialSender(WebSocketSession socket) {
        this.socket = socket;
    }

    /** Kept on the session itself, so it lives and dies with it. */
    static SerialSender of(WebSocketSession socket) {
        return (SerialSender) socket.getAttributes().computeIfAbsent(ATTRIBUTE, key -> new SerialSender(socket));
    }

    /** @return whether the frame was queued, not yet written: false when the socket is closing or its backlog is full */
    boolean send(TextMessage frame) {
        if (closed.get()) {
            return false;
        }
        if (size.incrementAndGet() > MAX_PENDING) {
            size.decrementAndGet();
            log.debug("push backlog full: closing socket");
            close();
            return false;
        }
        pending.add(frame);
        if (draining.compareAndSet(false, true)) {
            Thread.ofVirtual().name("ws-push").start(this::drain);
        }
        return true;
    }

    private void drain() {
        while (true) {
            TextMessage frame;
            while ((frame = pending.poll()) != null) {
                size.decrementAndGet();
                if (closed.get()) {
                    pending.clear();
                    return;
                }
                try {
                    socket.sendMessage(frame);
                } catch (IOException | IllegalStateException | SessionLimitExceededException e) {
                    log.debug("push failed: {}", e.getClass().getSimpleName());
                    close();
                    pending.clear();
                    return;
                }
            }
            draining.set(false);
            // A frame added after the last poll but before the flag dropped would otherwise wait for the next send.
            if (pending.isEmpty() || !draining.compareAndSet(false, true)) {
                return;
            }
        }
    }

    /**
     * Once, and on its own virtual thread: Tomcat's close frame is a blocking write that waits behind a stuck one, and
     * the caller may be the node-channel thread every other socket depends on.
     */
    private void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        Thread.ofVirtual().name("ws-push-close").start(() -> {
            try {
                socket.close(CloseStatus.SESSION_NOT_RELIABLE);
            } catch (IOException e) {
                log.debug("close failed: {}", e.getClass().getSimpleName());
            }
        });
    }
}
