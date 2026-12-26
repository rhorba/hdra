package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import ma.hdra.messaging.ConversationChanged;
import ma.hdra.messaging.MessageStored;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Who a stored message goes to: every routed device but the one that sent it (story 2.1). Story 6.3: each payload
 * carries the trace it was published in, and old and new nodes read each other's payloads during a rolling update.
 */
class RedisLiveDeliveryTest {

    final RouteTable routes = mock(RouteTable.class);
    final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    final JsonMapper json = JsonMapper.builder().build();
    final TestTracing tracing = new TestTracing();
    final RedisLiveDelivery delivery = new RedisLiveDelivery(routes, redis, json, tracing.traceParents());

    RedisLiveDeliveryTest() {
        Map<String, Map<String, String>> routed = new LinkedHashMap<>();
        routed.put("amina", Map.of("phone", "n1", "laptop", "n2"));
        routed.put("youssef", Map.of("web", "n1"));
        when(routes.devicesOf(any())).thenReturn(routed);
    }

    @Test
    void aSentMessageSkipsOnlyTheSendingDevice() {
        delivery.deliver(
                new MessageStored("c-1", 4, "amina", "phone", "m-4", "TEXT", new byte[] {1}, 1, Instant.EPOCH),
                List.of("amina", "youssef"));

        assertThat(targets()).containsExactlyInAnyOrder("amina/laptop", "youssef/web");
    }

    /** Story 4.4: a delete comes over REST, from no device, so every device of the deleter gets the event too. */
    @Test
    void aDeleteEventWithNoDeviceGoesToEveryDeviceOfTheDeleter() {
        delivery.deliver(
                new MessageStored("c-1", 8, "amina", null, "delete:4", "DELETE", null, 0, Instant.EPOCH, null, 4L),
                List.of("amina", "youssef"));

        assertThat(targets()).containsExactlyInAnyOrder("amina/phone", "amina/laptop", "youssef/web");
    }

    @Test
    void aGroupChangeGoesToEveryDeviceWithTheIdOnly() {
        delivery.deliverConversationChanged(new ConversationChanged("c-1", java.util.Set.of("amina", "youssef")));

        assertThat(targets()).containsExactlyInAnyOrder("amina/phone", "amina/laptop", "youssef/web");
        assertThat(payloads()).allSatisfy(p -> assertThat(p.conversation()).isEqualTo(new NodePayload.Changed("c-1")));
    }

    // ---- story 6.3: trace context across the node channel ----

    @Test
    void aPayloadCarriesTheTraceItWasPublishedIn() {
        var consumer = tracing.tracer.nextSpan().name("fanout").start();
        try (var ignored = tracing.tracer.withSpan(consumer)) {
            delivery.deliver(
                    new MessageStored("c-1", 4, "amina", "phone", "m-4", "TEXT", new byte[] {1}, 1, Instant.EPOCH),
                    List.of("amina", "youssef"));
        } finally {
            consumer.end();
        }

        assertThat(payloads())
                .isNotEmpty()
                .allSatisfy(p -> assertThat(p.traceparent())
                        // The flags byte is the SDK's (sampled, and W3C level 2 "random"): the ids are the point.
                        .startsWith("00-" + consumer.context().traceId() + "-"
                                + consumer.context().spanId() + "-"));
    }

    @Test
    void withNoTraceThePayloadHasNoTraceparent() {
        delivery.deliver(
                new MessageStored("c-1", 4, "amina", "phone", "m-4", "TEXT", new byte[] {1}, 1, Instant.EPOCH),
                List.of("amina", "youssef"));

        assertThat(payloads())
                .isNotEmpty()
                .allSatisfy(p -> assertThat(p.traceparent()).isNull());
    }

    @Test
    void aPayloadFromANodeWithoutTracingIsStillRead() {
        var old = "{\"targets\":[{\"userId\":\"amina\",\"deviceId\":\"phone\"}],"
                + "\"typing\":{\"conversationId\":\"c-1\",\"userId\":\"youssef\"}}";

        var payload = json.readValue(old, NodePayload.class);

        assertThat(payload.traceparent()).isNull();
        assertThat(payload.typing()).isEqualTo(new NodePayload.Typing("c-1", "youssef"));
    }

    @Test
    void aNodeWithoutTracingStillReadsATracedPayload() {
        var traced = json.writeValueAsString(NodePayload.typing(
                        List.of(new NodePayload.Target("amina", "phone")), new NodePayload.Typing("c-1", "youssef"))
                .traced("00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01"));

        // What the node before story 6.3 deserializes into, with the same mapper defaults as Boot's.
        var payload = json.readValue(traced, PayloadBeforeTracing.class);

        assertThat(payload.typing()).isEqualTo(new NodePayload.Typing("c-1", "youssef"));
    }

    record PayloadBeforeTracing(
            List<NodePayload.Target> targets,
            MessageStored event,
            ma.hdra.receipts.ReceiptAdvanced receipt,
            NodePayload.Typing typing) {}

    private List<NodePayload> payloads() {
        var payloads = ArgumentCaptor.forClass(String.class);
        verify(redis, org.mockito.Mockito.atLeastOnce()).convertAndSend(any(String.class), payloads.capture());
        return payloads.getAllValues().stream()
                .map(p -> json.readValue(p, NodePayload.class))
                .toList();
    }

    private List<String> targets() {
        var payloads = ArgumentCaptor.forClass(String.class);
        verify(redis, org.mockito.Mockito.atLeastOnce()).convertAndSend(any(String.class), payloads.capture());
        return payloads.getAllValues().stream()
                .map(p -> json.readValue(p, NodePayload.class))
                .flatMap(p -> p.targets().stream())
                .map(t -> t.userId() + "/" + t.deviceId())
                .toList();
    }
}
