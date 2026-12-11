package ma.hdra.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;

/** The fan-out group starts at the latest offset: a record sent before its partitions are assigned is never pushed. */
public final class FanoutReady {

    private FanoutReady() {}

    public static void await(KafkaListenerEndpointRegistry registry) throws InterruptedException {
        await(registry, "fanout");
    }

    /** The same wait for any listener id; story 4.1's {@code media-thumbnails} group also starts at the latest offset. */
    public static void await(KafkaListenerEndpointRegistry registry, String listenerId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (true) {
            var container = registry.getListenerContainer(listenerId);
            var partitions = container == null ? null : container.getAssignedPartitions();
            if (partitions != null && !partitions.isEmpty()) {
                return;
            }
            assertThat(System.nanoTime())
                    .as(listenerId + " partitions not assigned in time")
                    .isLessThan(deadline);
            Thread.sleep(200);
        }
    }
}
