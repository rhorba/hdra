package ma.hdra.gateway.adapter.ws;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Story 6.1, devops doc "rolling update with preStop draining": the first thing stopped when the pod shuts down. By
 * then the pod is out of the Service (preStop sleep, readiness down), so clients told {@code 4503} reconnect to another
 * pod. Phase {@link SmartLifecycle#DEFAULT_PHASE} stops before the web server's graceful shutdown and before the Kafka
 * listeners, so live pushes can still go out while sockets close.
 */
@Component
class GatewayDrain implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(GatewayDrain.class);

    private final GatewayHandler handler;
    private final Duration timeout;
    private volatile boolean running;

    GatewayDrain(GatewayHandler handler, GatewayProperties properties) {
        this.handler = handler;
        this.timeout = properties.drainTimeout();
    }

    @Override
    public void start() {
        // A stop is not always the end: Spring's test context cache pauses idle contexts and starts them again
        handler.resume();
        running = true;
    }

    @Override
    public void stop() {
        try {
            var left = handler.drain(timeout);
            if (left > 0) {
                log.warn("Drain ended with {} sockets still closing after {}", left, timeout);
            } else {
                log.info("Drained all sockets");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            running = false;
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public int getPhase() {
        return DEFAULT_PHASE;
    }
}
