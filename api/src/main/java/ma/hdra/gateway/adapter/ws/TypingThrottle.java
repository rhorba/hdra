package ma.hdra.gateway.adapter.ws;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Story 2.3: at most one typing push per user and conversation every {@link #INTERVAL}, on this node. Clients send
 * typing on keystrokes; their indicator lasts 5 s, so one push per 3 s keeps it lit. A dropped frame does not restart
 * the interval. A sweep forgets entries whose interval has elapsed, so idle typists cost no memory.
 */
@Component
class TypingThrottle implements DisposableBean {

    static final Duration INTERVAL = Duration.ofSeconds(3);
    static final Duration SWEEP_EVERY = Duration.ofMinutes(1);

    /** Key: conversationId and userId; record equality, so no separator can make two pairs collide. */
    private record Key(String userId, String conversationId) {}

    private final Map<Key, Long> lastPass = new ConcurrentHashMap<>();
    private final long intervalNanos;
    private final LongSupplier nanoClock;
    private final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(
            Thread.ofVirtual().name("typing-sweep").factory());

    @Autowired
    TypingThrottle() {
        this(INTERVAL, System::nanoTime);
    }

    TypingThrottle(Duration interval, LongSupplier nanoClock) {
        this.intervalNanos = interval.toNanos();
        this.nanoClock = nanoClock;
        sweeper.scheduleWithFixedDelay(
                this::sweep, SWEEP_EVERY.toMillis(), SWEEP_EVERY.toMillis(), TimeUnit.MILLISECONDS);
    }

    boolean tryAcquire(String userId, String conversationId) {
        long now = nanoClock.getAsLong();
        var passed = new boolean[1];
        lastPass.compute(new Key(userId, conversationId), (key, last) -> {
            passed[0] = last == null || now - last >= intervalNanos;
            return passed[0] ? now : last;
        });
        return passed[0];
    }

    void sweep() {
        long now = nanoClock.getAsLong();
        lastPass.keySet()
                .forEach(key -> lastPass.computeIfPresent(key, (k, last) -> now - last >= intervalNanos ? null : last));
    }

    boolean isTracked(String userId, String conversationId) {
        return lastPass.containsKey(new Key(userId, conversationId));
    }

    @Override
    public void destroy() {
        sweeper.shutdownNow();
    }
}
