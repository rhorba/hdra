package ma.hdra.gateway.adapter.ws;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import java.io.IOException;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import ma.hdra.gateway.adapter.ws.FrameCodec.FrameRejected;
import ma.hdra.gateway.adapter.ws.FrameCodec.Reason;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.ReadCursors;
import ma.hdra.receipts.ReceiptRecorder;
import ma.hdra.users.UserDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.SessionLimitExceededException;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * {@code /ws} (story 1.3). A socket is anonymous until its first frame, {@code auth}, carries a valid token within
 * the deadline; then it speaks for that token's subject until the token expires (security doc §2). Frames are
 * logged by type and size only.
 */
@Component
class GatewayHandler extends TextWebSocketHandler implements DisposableBean {

    static final CloseStatus UNAUTHENTICATED = new CloseStatus(4401, "unauthenticated");
    static final CloseStatus TOKEN_EXPIRED = new CloseStatus(4401, "token expired");
    /** 1013 would fit, but some clients (Tomcat's) reject 1012–2999 as a protocol error. */
    static final CloseStatus TRY_AGAIN_LATER = new CloseStatus(4503, "try again later");

    static final CloseStatus REPLACED = new CloseStatus(4409, "replaced by a newer connection");
    /**
     * Story 6.1: this pod is shutting down (rolling update). Same code as {@link #TRY_AGAIN_LATER}, so every client
     * reconnects with backoff, reaching a pod that is still ready, and syncs from its cursors.
     */
    static final CloseStatus SERVER_RESTARTING = new CloseStatus(4503, "server restarting");

    /** Story 4.3: the user already has the maximum of other live devices; the client retries with backoff. */
    static final CloseStatus TOO_MANY_CONNECTIONS = new CloseStatus(4429, "too many connections");

    /**
     * Story 6.3: one {@code send} frame, the root of the message's trace (its Mongo commands and the Kafka produce run
     * inside it). Tagged with {@link #OUTCOME} only: never ids or content.
     */
    static final String SEND_OBSERVATION = "ws.send";

    /** {@code ack}, a rejection reason, {@code RATE_LIMITED}, {@code UNAVAILABLE} or {@code INVALID}. */
    static final String OUTCOME = "outcome";

    private static final String ACK = "ack";

    /** Story 6.3: around the 200 ms p99 target (system design, latency), fine enough for a p95/p99; 5 s is an outage. */
    private static final Duration[] ACK_BUCKETS = {
        Duration.ofMillis(10),
        Duration.ofMillis(25),
        Duration.ofMillis(50),
        Duration.ofMillis(100),
        Duration.ofMillis(200),
        Duration.ofMillis(400),
        Duration.ofSeconds(1),
        Duration.ofSeconds(5)
    };

    private static final Logger log = LoggerFactory.getLogger(GatewayHandler.class);
    private static final int SEND_TIME_LIMIT_MS = 10_000;
    private static final int SEND_BUFFER_LIMIT_BYTES = 512 * 1024;

    /** One socket's state. Auth and timers race only on these fields, under {@link #lock}. */
    private static final class Connection {
        final WebSocketSession socket;
        String userId;
        String deviceId;
        ScheduledFuture<?> timer;
        boolean closed;
        /** Not {@code synchronized}: a monitor would pin the virtual thread on Java 21. */
        final ReentrantLock lock = new ReentrantLock();

        Connection(WebSocketSession socket) {
            this.socket = socket;
        }
    }

    private final FrameCodec codec;
    private final SessionRegistry registry;
    private final JwtDecoder jwtDecoder;
    private final MessageSender messages;
    private final ReceiptRecorder receipts;
    private final TypingRelay typing;
    private final SendRateLimiter rateLimiter;
    private final RouteTable routes;
    private final UserDirectory users;
    private final Duration authDeadline;
    private final ObservationRegistry observations;
    private final Clock clock;
    private final Timer ackLatency;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();
    /** Story 6.1: set once by {@link #drain}; never cleared, since the pod is going away. */
    private volatile boolean draining;

    private final ScheduledThreadPoolExecutor timers = new ScheduledThreadPoolExecutor(
            1, Thread.ofVirtual().name("ws-timer").factory());

    GatewayHandler(
            FrameCodec codec,
            SessionRegistry registry,
            JwtDecoder jwtDecoder,
            MessageSender messages,
            ReceiptRecorder receipts,
            TypingRelay typing,
            SendRateLimiter rateLimiter,
            RouteTable routes,
            UserDirectory users,
            GatewayProperties properties,
            ObservationRegistry observations,
            MeterRegistry meters) {
        this.codec = codec;
        this.registry = registry;
        this.jwtDecoder = jwtDecoder;
        this.messages = messages;
        this.receipts = receipts;
        this.typing = typing;
        this.rateLimiter = rateLimiter;
        this.routes = routes;
        this.users = users;
        this.authDeadline = properties.authDeadline();
        this.observations = observations;
        this.clock = meters.config().clock();
        this.ackLatency = Timer.builder("msg.ack.latency")
                .description("From receiving a send frame to sending its ack; acked sends only")
                .serviceLevelObjectives(ACK_BUCKETS)
                .register(meters);
        // A cancelled expiry timer would otherwise pin its closed socket in memory until the token expires.
        timers.setRemoveOnCancelPolicy(true);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        var conn = new Connection(
                new ConcurrentWebSocketSessionDecorator(session, SEND_TIME_LIMIT_MS, SEND_BUFFER_LIMIT_BYTES));
        connections.put(session.getId(), conn);
        conn.lock.lock();
        try {
            conn.timer = schedule(authDeadline, () -> closeIfAnonymous(conn));
        } finally {
            conn.lock.unlock();
        }
        // Checked after the put: drain sets the flag before it walks the map, so a socket is either walked or sees it.
        if (draining) {
            close(conn.socket, SERVER_RESTARTING);
        }
    }

    /** Ends a drain: a context stopped and started again (not only at shutdown) accepts sockets again. */
    void resume() {
        draining = false;
    }

    /**
     * Story 6.1, on shutdown: refuses new sockets and closes every open one with {@link #SERVER_RESTARTING}, then waits
     * up to {@code timeout} for their closes to be processed (routes released in Redis).
     *
     * @return the sockets still tracked when the wait ended
     */
    int drain(Duration timeout) throws InterruptedException {
        draining = true;
        for (var conn : connections.values()) {
            close(conn.socket, SERVER_RESTARTING);
        }
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!connections.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(50);
        }
        return connections.size();
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        var conn = connections.get(session.getId());
        if (conn == null) {
            return;
        }
        ClientFrame frame;
        try {
            frame = codec.decode(message.getPayload());
        } catch (FrameRejected e) {
            log.debug("frame rejected reason={} bytes={}", e.reason(), message.getPayloadLength());
            reject(conn, e.reason());
            return;
        }
        log.debug("frame type={} bytes={}", frame.getClass().getSimpleName(), message.getPayloadLength());

        if (userIdOf(conn) == null) {
            if (frame instanceof ClientFrame.Auth auth) {
                authenticate(conn, auth);
            } else {
                close(conn.socket, UNAUTHENTICATED);
            }
            return;
        }
        switch (frame) {
            case ClientFrame.Auth ignored -> send(conn, new ServerFrame.Error(null, "ALREADY_AUTHENTICATED"));
            case ClientFrame.Ping ignored -> {
                // The answer first: a slow Redis must not make a live socket look dead.
                send(conn, new ServerFrame.Pong());
                assignRoute(conn);
            }
            case ClientFrame.Send outgoing -> handleSend(conn, outgoing);
            case ClientFrame.Receipt receipt -> handleReceipt(conn, receipt);
            case ClientFrame.Typing typed -> typing.typing(userIdOf(conn), typed.conversationId());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        var conn = connections.remove(session.getId());
        if (conn == null) {
            return;
        }
        String userId;
        String deviceId;
        conn.lock.lock();
        try {
            conn.closed = true;
            conn.timer.cancel(false);
            userId = conn.userId;
            deviceId = conn.deviceId;
            if (userId != null) {
                registry.remove(userId, deviceId, conn.socket);
            }
        } finally {
            conn.lock.unlock();
        }
        // Outside the lock: a Redis round trip must not hold up this socket's timers.
        if (userId != null && registry.session(userId, deviceId).isEmpty()) {
            releaseRoute(userId, deviceId);
        }
        log.debug("socket closed code={}", status.getCode());
    }

    /** Whether the server still tracks this socket, i.e. its close has not been processed yet. */
    boolean tracks(String sessionId) {
        return connections.containsKey(sessionId);
    }

    @Override
    public void destroy() {
        timers.shutdownNow();
    }

    /**
     * Story 1.4: rate limit → {@link MessageSender} (seq, membership, dedupe, encryption, and for IMAGE the stored
     * object, story 4.1) → ack or error. Fields that do not fit the message type answer INVALID for that message.
     * Story 6.3: all of it inside {@link #SEND_OBSERVATION}, on this thread, so the store's spans are its children;
     * {@code msg.ack.latency} times the ones whose ack was sent.
     */
    private void handleSend(Connection conn, ClientFrame.Send frame) {
        long started = clock.monotonicTime();
        var observation = Observation.start(SEND_OBSERVATION, observations);
        try (var ignored = observation.openScope()) {
            observation.lowCardinalityKeyValue(OUTCOME, answerSend(conn, frame, started));
        } catch (RuntimeException e) {
            // Every ws.send series needs the same tag keys, or Prometheus drops the one that lacks it
            observation.lowCardinalityKeyValue(OUTCOME, "ERROR");
            observation.error(e);
            throw e;
        } finally {
            observation.stop();
        }
    }

    /** @return the outcome, for {@link #OUTCOME} */
    private String answerSend(Connection conn, ClientFrame.Send frame, long started) {
        var userId = userIdOf(conn);
        if (!rateLimiter.tryAcquire(userId)) {
            return error(conn, frame, "RATE_LIMITED");
        }
        var content = frame.content();
        if (content.isEmpty()) {
            return error(conn, frame, MessageSender.Reason.INVALID.name());
        }
        MessageSender.Result result;
        try {
            result =
                    messages.send(userId, deviceIdOf(conn), frame.conversationId(), frame.clientMsgId(), content.get());
        } catch (RuntimeException e) {
            // Storage trouble: the client keeps the message in its outbox and retries; the clientMsgId makes that safe.
            log.warn("send failed: {}", e.getClass().getSimpleName());
            return error(conn, frame, "UNAVAILABLE");
        }
        return switch (result) {
            case MessageSender.Result.Ack ack -> {
                var sent = send(
                        conn,
                        new ServerFrame.Ack(
                                frame.clientMsgId(), ack.seq(), ack.serverTs().toEpochMilli()));
                if (sent) {
                    ackLatency.record(clock.monotonicTime() - started, TimeUnit.NANOSECONDS);
                }
                yield ACK;
            }
            case MessageSender.Result.Rejected rejected ->
                error(conn, frame, rejected.reason().name());
        };
    }

    private String error(Connection conn, ClientFrame.Send frame, String code) {
        send(conn, new ServerFrame.Error(frame.clientMsgId(), code));
        return code;
    }

    /** Story 2.2: no reply either way; on storage trouble the client's next receipt or sync carries the cursor. */
    private void handleReceipt(Connection conn, ClientFrame.Receipt frame) {
        try {
            receipts.record(
                    userIdOf(conn),
                    deviceIdOf(conn),
                    frame.conversationId(),
                    frame.upToSeq(),
                    ReadCursors.Kind.valueOf(frame.kind()));
        } catch (RuntimeException e) {
            log.warn("receipt failed: {}", e.getClass().getSimpleName());
        }
    }

    private void reject(Connection conn, Reason reason) {
        if (reason == Reason.TOO_LARGE) {
            close(conn.socket, CloseStatus.TOO_BIG_TO_PROCESS);
        } else if (userIdOf(conn) == null) {
            close(conn.socket, UNAUTHENTICATED);
        } else {
            send(conn, ServerFrame.Error.of(reason));
        }
    }

    private void authenticate(Connection conn, ClientFrame.Auth auth) {
        String userId;
        Instant expiresAt;
        Jwt jwt;
        try {
            jwt = jwtDecoder.decode(auth.accessToken());
            userId = jwt.getSubject();
            expiresAt = jwt.getExpiresAt();
        } catch (JwtException e) {
            log.debug("auth rejected: {}", e.getClass().getSimpleName());
            close(conn.socket, UNAUTHENTICATED);
            return;
        } catch (RuntimeException e) {
            // e.g. Keycloak unreachable while resolving the issuer: not the client's fault, so it retries later.
            log.warn("auth unavailable: {}", e.getClass().getSimpleName());
            close(conn.socket, TRY_AGAIN_LATER);
            return;
        }
        if (userId == null || expiresAt == null) {
            close(conn.socket, UNAUTHENTICATED);
            return;
        }
        if (!claimRoute(userId, auth.deviceId())) {
            conn.lock.lock();
            try {
                // Marked now, so the auth-deadline timer does not close it a second time.
                conn.closed = true;
                conn.timer.cancel(false);
            } finally {
                conn.lock.unlock();
            }
            close(conn.socket, TOO_MANY_CONNECTIONS);
            return;
        }
        // Story 3.0: a user who only ever connects is still findable; best effort, never fails the auth. After the
        // claim, so a refused device retrying every 15-30 s costs no write.
        users.record(jwt);

        Optional<WebSocketSession> replaced = Optional.empty();
        boolean registered = false;
        conn.lock.lock();
        try {
            if (!conn.closed) {
                conn.timer.cancel(false);
                conn.userId = userId;
                conn.deviceId = auth.deviceId();
                replaced = registry.register(userId, auth.deviceId(), conn.socket);
                registered = true;
                conn.timer =
                        schedule(Duration.between(Instant.now(), expiresAt), () -> close(conn.socket, TOKEN_EXPIRED));
            }
        } finally {
            conn.lock.unlock();
        }
        if (!registered) {
            // Closed (auth deadline) while the route was being claimed: give the slot back unless another socket here
            // holds the device.
            if (registry.session(userId, auth.deviceId()).isEmpty()) {
                releaseRoute(userId, auth.deviceId());
            }
            return;
        }
        replaced.ifPresent(old -> close(old, REPLACED));
        send(conn, new ServerFrame.Authenticated(userId));
        // The claim ran before registering, so an older socket of this device closing in between found no session here
        // and released the route; claim it again now that this socket is registered (uncapped: the device holds it).
        assignRoute(conn);
    }

    /**
     * Story 4.3: auth claims this device's route under the per-user device cap, before the socket is registered.
     * Fail-open: with Redis in trouble the cap cannot be checked, and pushes degrade as on any route failure, but the
     * socket is let in.
     */
    private boolean claimRoute(String userId, String deviceId) {
        try {
            return routes.claim(userId, deviceId);
        } catch (RuntimeException e) {
            log.warn("route claim failed: {}", e.getClass().getSimpleName());
            return true;
        }
    }

    /** Story 2.1: every ping refreshes this device's route, never capped; Redis trouble degrades pushes only. */
    private void assignRoute(Connection conn) {
        try {
            routes.assign(userIdOf(conn), deviceIdOf(conn));
        } catch (RuntimeException e) {
            log.warn("route assign failed: {}", e.getClass().getSimpleName());
        }
    }

    private void releaseRoute(String userId, String deviceId) {
        try {
            routes.release(userId, deviceId);
        } catch (RuntimeException e) {
            log.warn("route release failed: {}", e.getClass().getSimpleName());
        }
    }

    private void closeIfAnonymous(Connection conn) {
        boolean anonymous;
        conn.lock.lock();
        try {
            anonymous = conn.userId == null && !conn.closed;
            // Marked now, not when the close callback runs, so an auth finishing meanwhile cannot register it.
            conn.closed |= anonymous;
        } finally {
            conn.lock.unlock();
        }
        if (anonymous) {
            close(conn.socket, UNAUTHENTICATED);
        }
    }

    private String deviceIdOf(Connection conn) {
        conn.lock.lock();
        try {
            return conn.deviceId;
        } finally {
            conn.lock.unlock();
        }
    }

    private String userIdOf(Connection conn) {
        conn.lock.lock();
        try {
            return conn.userId;
        } finally {
            conn.lock.unlock();
        }
    }

    /** Timer tasks hand the (possibly blocking) close to their own virtual thread so one slow peer stalls none. */
    private ScheduledFuture<?> schedule(Duration delay, Runnable task) {
        return timers.schedule(
                () -> Thread.ofVirtual().name("ws-timeout").start(task),
                Math.max(0, delay.toMillis()),
                TimeUnit.MILLISECONDS);
    }

    /**
     * @return false when the write failed, which closes the socket; true does not prove it was written, since a socket
     *     already closing drops it silently
     */
    private boolean send(Connection conn, ServerFrame frame) {
        try {
            conn.socket.sendMessage(new TextMessage(codec.encode(frame)));
            return true;
        } catch (IOException | IllegalStateException | SessionLimitExceededException e) {
            log.debug("send failed: {}", e.getClass().getSimpleName());
            close(conn.socket, CloseStatus.SESSION_NOT_RELIABLE);
            return false;
        }
    }

    private static void close(WebSocketSession socket, CloseStatus status) {
        try {
            socket.close(status);
        } catch (IOException e) {
            log.debug("close failed: {}", e.getClass().getSimpleName());
        }
    }
}
