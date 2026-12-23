package ma.hdra.messaging.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import io.micrometer.context.ContextRegistry;
import io.micrometer.context.ThreadLocalAccessor;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicReference;
import ma.hdra.messaging.MessageStored;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Story 2.1: the send path never waits for Kafka (system design §failures: a lost publish costs the live push only). */
class KafkaMessagePublisherTest {

    @SuppressWarnings("unchecked")
    final KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);

    final KafkaMessagePublisher publisher =
            new KafkaMessagePublisher(kafka, JsonMapper.builder().build());
    final CountDownLatch release = new CountDownLatch(1);

    @AfterEach
    void stop() throws InterruptedException {
        release.countDown();
        publisher.destroy();
    }

    @Test
    void returnsAtOnceWhileKafkaIsBlocked() {
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            release.await(); // a broker that does not answer
            return new CompletableFuture<>();
        });

        long start = System.nanoTime();
        for (int i = 0; i < 100; i++) {
            publisher.publish(event(i));
        }

        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofMillis(500));
    }

    @Test
    void sendsKeyedByConversation() {
        when(kafka.send(anyString(), anyString(), anyString())).thenReturn(new CompletableFuture<>());

        publisher.publish(event(1));

        verify(kafka, timeout(2_000)).send(eq(MessageStored.TOPIC), eq("c-1"), any(String.class));
    }

    @Test
    void aSendThatThrowsOrFailsLaterIsSwallowed() {
        when(kafka.send(anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("metadata timeout"))
                .thenReturn(CompletableFuture.failedFuture(new IllegalStateException("broker gone")));

        assertThatCode(() -> {
                    publisher.publish(event(1));
                    publisher.publish(event(2));
                })
                .doesNotThrowAnyException();
        verify(kafka, timeout(2_000).times(2)).send(anyString(), anyString(), anyString());
    }

    @Test
    void aFullQueueDropsInsteadOfBlocking() {
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            release.await();
            return new CompletableFuture<>();
        });

        long start = System.nanoTime();
        assertThatCode(() -> {
                    for (int i = 0; i < KafkaMessagePublisher.QUEUE_CAPACITY + 50; i++) {
                        publisher.publish(event(i));
                    }
                })
                .doesNotThrowAnyException();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(5));
    }

    /**
     * Story 6.3: the send runs on the publish worker, yet keeps the caller's context (the tracing scope, so the Kafka
     * producer span is a child of the WebSocket send). Checked with a plain thread local registered like the tracing
     * one, through the same {@link ContextRegistry}.
     */
    @Test
    void theSendSeesTheCallersContext() {
        var seen = new AtomicReference<String>();
        when(kafka.send(anyString(), anyString(), anyString())).thenAnswer(call -> {
            seen.set(CALLER.get());
            return new CompletableFuture<>();
        });

        CALLER.set("ws.send");
        try {
            publisher.publish(event(1));
        } finally {
            CALLER.remove();
        }

        verify(kafka, timeout(2_000)).send(anyString(), anyString(), anyString());
        assertThat(seen).hasValue("ws.send");
    }

    static final ThreadLocal<String> CALLER = new ThreadLocal<>();

    static {
        ContextRegistry.getInstance().registerThreadLocalAccessor(new ThreadLocalAccessor<String>() {
            @Override
            public Object key() {
                return "test.caller";
            }

            @Override
            public String getValue() {
                return CALLER.get();
            }

            @Override
            public void setValue(String value) {
                CALLER.set(value);
            }

            @Override
            public void setValue() {
                CALLER.remove();
            }
        });
    }

    private static MessageStored event(long seq) {
        return new MessageStored("c-1", seq, "amina", "phone", "m-" + seq, "TEXT", new byte[] {1}, 1, Instant.EPOCH);
    }
}
