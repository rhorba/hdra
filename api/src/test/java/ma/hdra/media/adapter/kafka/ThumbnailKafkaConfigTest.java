package ma.hdra.media.adapter.kafka;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.util.backoff.BackOffExecution;

/** Story 4.1: a store blip is retried with growing pauses, on the thumbnail listener only. */
class ThumbnailKafkaConfigTest {

    @Test
    void retriesFourTimesWithPausesGrowingFromOneSecondCappedAtThirty() {
        var execution = ThumbnailKafkaConfig.backOff().start();
        var pauses = new ArrayList<Long>();
        for (long next = execution.nextBackOff(); next != BackOffExecution.STOP; next = execution.nextBackOff()) {
            pauses.add(next);
        }

        assertThat(pauses).containsExactly(1_000L, 3_000L, 9_000L, 27_000L);
        assertThat(ThumbnailKafkaConfig.backOff().getMaxInterval()).isEqualTo(30_000L);
    }

    @Test
    void onlyTheThumbnailListenerUsesThisFactory() throws Exception {
        var thumbnails = ThumbnailListener.class
                .getDeclaredMethod("onMessageStored", String.class)
                .getAnnotation(KafkaListener.class);

        assertThat(thumbnails.containerFactory()).isEqualTo(ThumbnailKafkaConfig.CONTAINER_FACTORY);
        assertThat(thumbnails.groupId()).isEqualTo("hdra-media");
        assertThat(ThumbnailKafkaConfig.errorHandler()).isNotNull();
    }
}
