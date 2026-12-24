package ma.hdra.fanout.adapter.kafka;

import io.micrometer.core.instrument.Clock;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.messaging.MessageStored;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * System design §flow step 4: one node of the {@code hdra-fanout} group takes each stored message and hands its
 * recipients (named in the event since story 6.6; else loaded: the members who joined before it, database doc §3.6) to
 * the gateway, which routes to their online devices (ADR-4). A record that keeps failing is retried by Spring Kafka's
 * default error handler, then skipped: the live push is lost, sync is not.
 * Story 6.3: {@code fanout.lag} is each record's age on arrival; a retried record counts once per attempt.
 */
@Component
class FanoutListener {

    static final String GROUP = "hdra-fanout";

    /**
     * Story 6.3: fine below 500 ms, since the lag is part of that delivery target; up to 30 s, since a backlog (all
     * nodes restarting, a slow Mongo) shows here first.
     */
    private static final Duration[] LAG_BUCKETS = {
        Duration.ofMillis(10),
        Duration.ofMillis(50),
        Duration.ofMillis(100),
        Duration.ofMillis(250),
        Duration.ofMillis(500),
        Duration.ofSeconds(1),
        Duration.ofSeconds(5),
        Duration.ofSeconds(30)
    };

    private final ConversationMembers members;
    private final LiveDelivery delivery;
    private final JsonMapper json;
    private final Clock clock;
    private final Timer lag;

    FanoutListener(ConversationMembers members, LiveDelivery delivery, JsonMapper json, MeterRegistry meters) {
        this.members = members;
        this.delivery = delivery;
        this.json = json;
        this.clock = meters.config().clock();
        this.lag = Timer.builder("fanout.lag")
                .description("From a record's Kafka timestamp to the fan-out listener receiving it")
                .serviceLevelObjectives(LAG_BUCKETS)
                .register(meters);
    }

    /**
     * Story 6.4: one consumer per partition, so conversations wait for each other only within a partition. Records are
     * keyed by conversation, so each conversation keeps its order.
     */
    @KafkaListener(
            id = "fanout",
            groupId = GROUP,
            topics = MessageStored.TOPIC,
            concurrency = "${hdra.kafka.partitions:6}")
    void onMessageStored(@Payload String value, @Header(KafkaHeaders.RECEIVED_TIMESTAMP) long timestamp) {
        recordLag(timestamp);
        var event = json.readValue(value, MessageStored.class);
        var recipients = event.recipients() != null
                ? event.recipients()
                : members.recipientsOf(event.conversationId(), event.seq());
        delivery.deliver(event.withoutRecipients(), recipients);
    }

    /** Zero when the producing node's clock is ahead; nothing for a record without a timestamp (-1). */
    private void recordLag(long timestamp) {
        if (timestamp >= 0) {
            lag.record(Math.max(0, clock.wallTime() - timestamp), TimeUnit.MILLISECONDS);
        }
    }
}
