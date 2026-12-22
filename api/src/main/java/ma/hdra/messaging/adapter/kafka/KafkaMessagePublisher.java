package ma.hdra.messaging.adapter.kafka;

import io.micrometer.context.ContextSnapshotFactory;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.MessagePublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Publishes {@link MessageStored} as JSON, keyed by conversation (ADR-4). The ack never waits for Kafka: events go
 * through one worker thread, which keeps this node's publish order, and a bounded queue, so an outage drops live
 * pushes (sync repairs them) instead of stalling sends or filling the heap. Logs carry ids only. Story 6.3: each task
 * carries the caller's context (the tracing scope), so the producer span and its traceparent header continue the
 * WebSocket send's trace.
 */
@Component
class KafkaMessagePublisher implements MessagePublisher, DisposableBean {

    static final int QUEUE_CAPACITY = 10_000;

    private static final Logger log = LoggerFactory.getLogger(KafkaMessagePublisher.class);

    private final KafkaTemplate<String, String> kafka;
    private final JsonMapper json;
    private final ContextSnapshotFactory snapshots =
            ContextSnapshotFactory.builder().build();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1,
            1,
            0,
            TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(QUEUE_CAPACITY),
            Thread.ofVirtual().name("kafka-publish").factory(),
            (task, executor) -> log.warn(
                    executor.isShutdown()
                            ? "publish after shutdown: live push dropped, sync will repair"
                            : "publish queue full: live push dropped, sync will repair"));

    KafkaMessagePublisher(KafkaTemplate<String, String> kafka, JsonMapper json) {
        this.kafka = kafka;
        this.json = json;
    }

    @Override
    public void publish(MessageStored event) {
        worker.execute(snapshots.captureAll().wrap(() -> send(event)));
    }

    private void send(MessageStored event) {
        try {
            kafka.send(MessageStored.TOPIC, event.conversationId(), json.writeValueAsString(event))
                    .whenComplete((result, failure) -> {
                        if (failure != null) {
                            logFailure(event, failure);
                        }
                    });
        } catch (RuntimeException failure) {
            logFailure(event, failure);
        }
    }

    private static void logFailure(MessageStored event, Throwable failure) {
        log.warn(
                "publish failed: conversationId={} seq={} cause={}",
                event.conversationId(),
                event.seq(),
                failure.getClass().getSimpleName());
    }

    @Override
    public void destroy() throws InterruptedException {
        worker.shutdown();
        worker.awaitTermination(5, TimeUnit.SECONDS);
    }
}
