package ma.hdra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.metrics.test.autoconfigure.AutoConfigureMetrics;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.test.web.servlet.MockMvc;

/** Sprint 0: the context starts against real Mongo (replica set), Redis and Kafka, and the security baseline holds. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
@AutoConfigureMockMvc
@AutoConfigureMetrics // tests export no metrics by default; story 6.3 checks the real Prometheus scrape
class HdraApiApplicationIT {

    @Autowired
    MockMvc mvc;

    @Autowired
    KafkaListenerEndpointRegistry listeners;

    @Test
    void healthIsPublicAndUp() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    /** Story 6.3: Prometheus scrapes without a token; the series carry the service tag and no message data. */
    @Test
    void prometheusIsScrapedAnonymously() throws Exception {
        mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("application=\"hdra-api\"")));
    }

    /** Story 6.3, system design "Observability": the names dashboards and alerts use, present before any traffic. */
    @Test
    void theSixDesignMetricsAreScraped() throws Exception {
        var scrape = mvc.perform(get("/actuator/prometheus"))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString();

        assertThat(scrape.lines())
                .contains(
                        "# TYPE ws_connections gauge",
                        "# TYPE msg_ack_latency_seconds histogram",
                        "# TYPE msg_delivery_latency_seconds histogram",
                        "# TYPE fanout_lag_seconds histogram",
                        "# TYPE sync_gap_repairs_total counter",
                        "# TYPE ratelimit_rejections_total counter")
                .anyMatch(line -> line.startsWith("msg_ack_latency_seconds_bucket{") && line.contains("le=\"0.2\""))
                .anyMatch(
                        line -> line.startsWith("msg_delivery_latency_seconds_bucket{") && line.contains("le=\"0.5\""))
                .anyMatch(line -> line.startsWith("fanout_lag_seconds_bucket{"));
        for (var scope : List.of("send", "search", "presign", "write", "read")) {
            assertThat(scrape.lines())
                    .anyMatch(line ->
                            line.startsWith("ratelimit_rejections_total{") && line.contains("scope=\"" + scope + "\""));
        }
    }

    /** Story 6.5: on Java 21, consumers closing on virtual threads can deadlock the JVM (KafkaListenerThreadsConfig). */
    @Test
    void kafkaListenersRunOnPlatformThreads() throws Exception {
        assertThat(listeners.getListenerContainerIds()).hasSizeGreaterThanOrEqualTo(2); // fan-out and thumbnails
        for (var container : listeners.getListenerContainers()) {
            var virtual = new CompletableFuture<Boolean>();
            container
                    .getContainerProperties()
                    .getListenerTaskExecutor()
                    .execute(() -> virtual.complete(Thread.currentThread().isVirtual()));
            assertThat(virtual.get(5, TimeUnit.SECONDS))
                    .as("listener %s on a virtual thread", container.getListenerId())
                    .isFalse();
        }
    }

    @Test
    void apiRequiresAuthentication() throws Exception {
        mvc.perform(get("/api/v1/conversations")).andExpect(status().isUnauthorized());
    }
}
