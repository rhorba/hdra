package ma.hdra.shared.observability;

import static org.assertj.core.api.Assertions.assertThat;

import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.api.trace.SpanKind;
import io.opentelemetry.sdk.testing.exporter.InMemorySpanExporter;
import io.opentelemetry.sdk.trace.SdkTracerProvider;
import io.opentelemetry.sdk.trace.data.SpanData;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import ma.hdra.HdraApiApplication;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mongodb.MongoDBContainer;
import org.testcontainers.utility.DockerImageName;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 6.3 (system design "Observability"): one chat message is ONE trace across two nodes. A on node 1 sends; the
 * trace holds the {@code ws.send} on node 1, its Mongo commands, the Kafka produce, the fan-out consume (either node,
 * by partition) and the {@code ws.push} on node 2, where B's only device is: the traceparent crossed the Redis node
 * channel inside the payload. No span carries the text or the users' ids, and probes and scrapes are not traced.
 *
 * <p>Two nodes in one JVM as in CrossNodeDeliveryIT, tracing on (sampling 1), each node exporting to its own
 * in-memory exporter so the test knows which node recorded a span.
 */
class TraceContinuityIT {

    static final String TEXT = "a secret salam";
    static final String AMINA = "trace-amina";
    static final String YOUSSEF = "trace-youssef";

    static MongoDBContainer mongo = new MongoDBContainer(DockerImageName.parse("mongo:7.0"));
    static GenericContainer<?> redis =
            new GenericContainer<>(DockerImageName.parse("redis:7.4.12-alpine")).withExposedPorts(6379);
    static KafkaContainer kafka = new KafkaContainer(DockerImageName.parse("apache/kafka:4.4.0"));

    static ConfigurableApplicationContext node1;
    static ConfigurableApplicationContext node2;

    /** One exporter per node id. */
    static final Map<String, InMemorySpanExporter> EXPORTERS = new ConcurrentHashMap<>();

    @Configuration(proxyBeanMethods = false)
    static class Spans {
        @Bean
        InMemorySpanExporter inMemorySpanExporter(Environment env) {
            return EXPORTERS.computeIfAbsent(
                    env.getRequiredProperty("hdra.node-id"), id -> InMemorySpanExporter.create());
        }
    }

    @BeforeAll
    static void startTwoNodes() throws InterruptedException {
        mongo.start();
        redis.start();
        kafka.start();
        var key = new byte[32];
        new SecureRandom().nextBytes(key);
        var masterKey = Base64.getEncoder().encodeToString(key);
        node1 = start("node-1", masterKey);
        node2 = start("node-2", masterKey);
        KnownUsers.register(node1.getBean(MongoTemplate.class), AMINA, YOUSSEF);
        awaitAllPartitionsAssigned();
    }

    @AfterAll
    static void stopTwoNodes() {
        for (var node : List.of(node2, node1)) {
            if (node != null) {
                node.close();
            }
        }
        kafka.stop();
        redis.stop();
        mongo.stop();
        EXPORTERS.clear();
    }

    @BeforeEach
    void clearSpans() {
        flush();
        EXPORTERS.values().forEach(InMemorySpanExporter::reset);
    }

    @Test
    void aMessageIsOneTraceFromTheSendOnOneNodeToThePushOnTheOther() throws Exception {
        var conversationId = node1.getBean(ConversationService.class)
                .startDirect(AMINA, YOUSSEF)
                .conversation()
                .id();
        var aminaPhone = connect(node1, AMINA, "phone");
        var youssefLaptop = connect(node2, YOUSSEF, "laptop");

        aminaPhone.send(sendFrame("cmid-trace-7", conversationId, TEXT));
        youssefLaptop.nextMatching(f -> f.contains(TEXT), WsClient.WAIT);

        SpanData push = eventually(() -> spansOf("node-2")
                .filter(s -> s.getName().equals("ws.push"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("node 2 recorded no ws.push")));
        String traceId = push.getTraceId();

        eventually(() -> assertThat(trace(traceId))
                .anySatisfy(s -> {
                    assertThat(s.getName()).isEqualTo("ws.send");
                    assertThat(s.getParentSpanContext().isValid())
                            .as("ws.send is the root")
                            .isFalse();
                    assertThat(s.getAttributes().asMap()).anySatisfy((k, v) -> {
                        assertThat(k.getKey()).isEqualTo("outcome");
                        assertThat(v).isEqualTo("ack");
                    });
                })
                .anySatisfy(s -> {
                    assertThat(s.getKind()).isEqualTo(SpanKind.CLIENT);
                    assertThat(s.getAttributes().get(AttributeKey.stringKey("db.system.name")))
                            .isEqualTo("mongodb");
                })
                .anySatisfy(s -> assertThat(s.getKind()).isEqualTo(SpanKind.PRODUCER))
                .anySatisfy(s -> {
                    assertThat(s.getKind()).isEqualTo(SpanKind.CONSUMER);
                    assertThat(s.getName()).isNotEqualTo("ws.push");
                }));

        // Only node 1 holds the sending socket, so ws.send is node 1's; ws.push is node 2's alone (no target on 1).
        assertThat(spansOf("node-1").filter(s -> s.getTraceId().equals(traceId)))
                .anySatisfy(s -> assertThat(s.getName()).isEqualTo("ws.send"))
                .noneSatisfy(s -> assertThat(s.getName()).isEqualTo("ws.push"));

        // Bodies are ciphertext and ids are personal: neither reaches a span name or attribute.
        assertThat(trace(traceId))
                .allSatisfy(s -> assertThat(s.getName() + " " + s.getAttributes())
                        .doesNotContain(TEXT, AMINA, YOUSSEF, "cmid-trace-7", conversationId));

        aminaPhone.close();
        youssefLaptop.close();
    }

    @Test
    void probesAndScrapesAreNotTraced() throws Exception {
        var http = HttpClient.newHttpClient();
        for (var path : List.of("/actuator/health", "/actuator/prometheus")) {
            var response = http.send(
                    HttpRequest.newBuilder(URI.create("http://localhost:" + port(node1) + path))
                            .build(),
                    HttpResponse.BodyHandlers.discarding());
            assertThat(response.statusCode()).as(path).isEqualTo(200);
        }

        flush();

        assertThat(spansOf("node-1"))
                .noneSatisfy(
                        s -> assertThat(s.getName() + " " + s.getAttributes()).contains("actuator"));
    }

    /** Story 6.3, rolling update: a node before 6.3 reads a payload with the new traceparent field. */
    @Test
    void theAppsMapperIgnoresUnknownPayloadFields() {
        assertThat(node1.getBean(JsonMapper.class).isEnabled(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES))
                .isFalse();
    }

    private static Stream<SpanData> spansOf(String nodeId) {
        return EXPORTERS.get(nodeId).getFinishedSpanItems().stream();
    }

    private static List<SpanData> trace(String traceId) {
        return EXPORTERS.values().stream()
                .flatMap(e -> e.getFinishedSpanItems().stream())
                .filter(s -> s.getTraceId().equals(traceId))
                .toList();
    }

    /** Spans end just after the frame is handed on, and export in batches: flush and retry for up to 10 s. */
    private static <T> T eventually(java.util.function.Supplier<T> check) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(10).toNanos();
        while (true) {
            flush();
            try {
                return check.get();
            } catch (AssertionError e) {
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(200);
            }
        }
    }

    private static void flush() {
        for (var node : List.of(node1, node2)) {
            node.getBean(SdkTracerProvider.class).forceFlush().join(10, TimeUnit.SECONDS);
        }
    }

    private static ConfigurableApplicationContext start(String nodeId, String masterKey) {
        return new SpringApplicationBuilder(HdraApiApplication.class, StubJwt.class, Spans.class)
                .run(
                        "--server.port=0",
                        "--hdra.node-id=" + nodeId,
                        "--hdra.crypto.master-key=" + masterKey,
                        "--management.tracing.sampling.probability=1.0",
                        "--spring.mongodb.uri=" + mongo.getReplicaSetUrl("hdra"),
                        "--spring.data.redis.url=redis://" + redis.getHost() + ":" + redis.getMappedPort(6379),
                        "--spring.kafka.bootstrap-servers=" + kafka.getBootstrapServers());
    }

    /** The fan-out group starts at the latest offset, so a record sent before assignment would never be pushed. */
    private static void awaitAllPartitionsAssigned() throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (assigned(node1) + assigned(node2) < 6) {
            assertThat(System.nanoTime())
                    .as("fan-out partitions not assigned in time")
                    .isLessThan(deadline);
            Thread.sleep(200);
        }
    }

    private static int assigned(ConfigurableApplicationContext node) {
        var container = node.getBean(KafkaListenerEndpointRegistry.class).getListenerContainer("fanout");
        var partitions = container == null ? null : container.getAssignedPartitions();
        return partitions == null ? 0 : partitions.size();
    }

    /** Authenticated, and its route written: the gateway answers before the route write. */
    private static WsClient connect(ConfigurableApplicationContext node, String userId, String deviceId)
            throws Exception {
        var client = WsClient.authenticated(port(node), userId, deviceId);
        var routes = node.getBean(StringRedisTemplate.class);
        long deadline = System.nanoTime() + WsClient.WAIT.toNanos();
        while (routes.opsForHash().get("route:" + userId, deviceId) == null) {
            assertThat(System.nanoTime()).as("route not written in time").isLessThan(deadline);
            Thread.sleep(20);
        }
        return client;
    }

    private static int port(ConfigurableApplicationContext node) {
        return Integer.parseInt(node.getEnvironment().getRequiredProperty("local.server.port"));
    }

    private static String sendFrame(String clientMsgId, String conversationId, String body) {
        return "{\"type\":\"send\",\"clientMsgId\":\"" + clientMsgId + "\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"" + body + "\"}";
    }
}
