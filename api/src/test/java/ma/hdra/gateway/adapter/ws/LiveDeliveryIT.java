package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.gateway.LiveDelivery;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.BodyCipher;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Story 2.1: route:{userId} per device, node channels, and the msg push (database doc §5, ADR-4). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"hdra.node-id=node-it"})
@Import({TestcontainersConfiguration.class, StubJwt.class})
class LiveDeliveryIT {

    static final Duration QUIET = Duration.ofSeconds(1);

    @LocalServerPort
    int port;

    @Autowired
    LiveDelivery delivery;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    RedisConnectionFactory connections;

    @Autowired
    BodyCipher cipher;

    final JsonMapper json = JsonMapper.builder().build();

    // --- routes ---------------------------------------------------------------------------------------------------

    @Test
    void anAuthenticatedDeviceIsRoutedToThisNodeForAtMostTheTtl() throws Exception {
        var client = connect("rt-amina", "phone");

        assertThat(redis.opsForHash().get("route:rt-amina", "phone")).isEqualTo("node-it");
        assertThat(fieldTtl("route:rt-amina", "phone")).isBetween(1L, 60L);
        client.close();
    }

    @Test
    void aPingRefreshesTheRoute() throws Exception {
        var client = connect("rt-youssef", "phone");
        setFieldTtl("route:rt-youssef", "phone", 5);

        client.send("{\"type\":\"ping\"}");
        client.nextMatching(f -> f.contains("pong"), WsClient.WAIT);

        // The route write follows the pong.
        awaitTrue(() -> fieldTtl("route:rt-youssef", "phone") > 50L);
        client.close();
    }

    @Test
    void closingRemovesTheRouteOfThatDeviceOnly() throws Exception {
        var phone = connect("rt-salma", "phone");
        var laptop = connect("rt-salma", "laptop");

        phone.close();

        awaitTrue(() -> !redis.opsForHash().hasKey("route:rt-salma", "phone"));
        assertThat(redis.opsForHash().get("route:rt-salma", "laptop")).isEqualTo("node-it");
        laptop.close();
    }

    @Test
    void aReconnectOnThisNodeKeepsTheRouteWhenTheReplacedSocketCloses() throws Exception {
        var first = connect("rt-nadia", "phone");
        var second = connect("rt-nadia", "phone"); // closes the first as REPLACED (4409)

        Thread.sleep(QUIET.toMillis()); // the replaced socket's close has been processed
        assertThat(redis.opsForHash().get("route:rt-nadia", "phone")).isEqualTo("node-it");
        second.close();
        first.close();
    }

    @Test
    void closingKeepsARouteThatAnotherNodeTookOver() throws Exception {
        var phone = connect("rt-karim", "phone");
        // The device reconnected on another node before this socket's close was processed.
        redis.opsForHash().put("route:rt-karim", "phone", "node-other");

        phone.close();

        Thread.sleep(QUIET.toMillis());
        assertThat(redis.opsForHash().get("route:rt-karim", "phone")).isEqualTo("node-other");
    }

    // --- delivery -------------------------------------------------------------------------------------------------

    @Test
    void pushesToEveryRecipientDeviceExceptTheSendingDevice() throws Exception {
        var aminaPhone = connect("lv-amina", "phone");
        var aminaLaptop = connect("lv-amina", "laptop");
        var youssefPhone = connect("lv-youssef", "phone");
        var event = stored("lv-amina", "phone", "salam");

        delivery.deliver(event, List.of("lv-amina", "lv-youssef", "lv-offline"));

        for (var client : List.of(aminaLaptop, youssefPhone)) {
            JsonNode msg = json.readTree(client.nextMatching(f -> f.contains("\"msg\""), WsClient.WAIT));
            assertThat(msg.get("conversationId").asString()).isEqualTo(event.conversationId());
            assertThat(msg.get("seq").asLong()).isEqualTo(event.seq());
            assertThat(msg.get("senderId").asString()).isEqualTo("lv-amina");
            assertThat(msg.get("clientMsgId").asString()).isEqualTo("m-1");
            assertThat(msg.get("messageType").asString()).isEqualTo("TEXT");
            assertThat(msg.get("body").asString()).isEqualTo("salam");
            assertThat(msg.get("serverTs").asLong()).isEqualTo(event.createdAt().toEpochMilli());
        }
        aminaPhone.assertNone(f -> f.contains("\"msg\""), QUIET);
        for (var client : List.of(aminaPhone, aminaLaptop, youssefPhone)) {
            client.close();
        }
    }

    @Test
    void aDeviceOnAnotherNodeGetsOnePayloadOnThatNodesChannelWithoutThePlaintext() throws Exception {
        redis.opsForHash().put("route:lv-remote", "tablet", "node-far");
        BlockingQueue<String> far = new LinkedBlockingQueue<>();
        var listener = new RedisMessageListenerContainer();
        listener.setConnectionFactory(connections);
        listener.addMessageListener(
                (message, pattern) -> far.add(new String(message.getBody())), new ChannelTopic("hdra:node:node-far"));
        listener.afterPropertiesSet();
        listener.start();
        try {
            Thread.sleep(300); // let the subscription settle
            var event = stored("lv-sender", "phone", "far away words");

            delivery.deliver(event, List.of("lv-sender", "lv-remote"));

            var payload = far.poll(WsClient.WAIT.toMillis(), TimeUnit.MILLISECONDS);
            assertThat(payload).isNotNull().doesNotContain("far away words");
            JsonNode node = json.readTree(payload);
            assertThat(node.get("targets")).hasSize(1);
            assertThat(node.get("targets").get(0).get("userId").asString()).isEqualTo("lv-remote");
            assertThat(node.get("targets").get(0).get("deviceId").asString()).isEqualTo("tablet");
            assertThat(node.get("event").get("seq").asLong()).isEqualTo(event.seq());
            assertThat(far.poll(QUIET.toMillis(), TimeUnit.MILLISECONDS)).isNull();
        } finally {
            listener.stop();
            listener.destroy();
            redis.delete("route:lv-remote");
        }
    }

    @Test
    void pushesForOneDeviceArriveInTheOrderTheyWereDelivered() throws Exception {
        var phone = connect("lv-order", "phone");
        var first = stored("lv-sender", "phone", "m");

        for (long seq = 1; seq <= 50; seq++) {
            delivery.deliver(
                    new MessageStored(
                            first.conversationId(),
                            seq,
                            "lv-sender",
                            "phone",
                            "m-" + seq,
                            "TEXT",
                            first.bodyEnc(),
                            first.keyVersion(),
                            first.createdAt()),
                    List.of("lv-order"));
        }

        var seqs = new java.util.ArrayList<Long>();
        for (int i = 0; i < 50; i++) {
            seqs.add(json.readTree(phone.nextMatching(f -> f.contains("\"msg\""), WsClient.WAIT))
                    .get("seq")
                    .asLong());
        }
        assertThat(seqs).isSorted().hasSize(50).doesNotHaveDuplicates();
        phone.close();
    }

    @Test
    void aBodyThatDoesNotOpenIsNotPushed() throws Exception {
        var phone = connect("lv-salma", "phone");
        var good = stored("lv-sender", "phone", "fine");
        var bad = new MessageStored(
                good.conversationId(),
                good.seq() + 1,
                "lv-sender",
                "phone",
                "m-2",
                "TEXT",
                new byte[40],
                1,
                good.createdAt());

        delivery.deliver(bad, List.of("lv-salma"));
        delivery.deliver(good, List.of("lv-salma"));

        var msg = json.readTree(phone.nextMatching(f -> f.contains("\"msg\""), WsClient.WAIT));
        assertThat(msg.get("seq").asLong()).isEqualTo(good.seq());
        phone.assertNone(f -> f.contains("\"msg\""), QUIET);
        phone.close();
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    /** Authenticated, and its route written: the gateway answers before the route write (story 2.1). */
    private WsClient connect(String userId, String deviceId) throws Exception {
        var client = WsClient.authenticated(port, userId, deviceId);
        awaitTrue(() -> "node-it".equals(redis.opsForHash().get("route:" + userId, deviceId)));
        return client;
    }

    private MessageStored stored(String senderId, String deviceId, String body) {
        var conversationId = new ObjectId().toHexString();
        var sealed = cipher.seal(conversationId, body);
        return new MessageStored(
                conversationId,
                7,
                senderId,
                deviceId,
                "m-1",
                "TEXT",
                sealed.bodyEnc(),
                sealed.keyVersion(),
                Instant.now().truncatedTo(ChronoUnit.MILLIS));
    }

    private long fieldTtl(String key, String field) {
        var script = RedisScript.of("return redis.call('HTTL', KEYS[1], 'FIELDS', 1, ARGV[1])[1]", Long.class);
        return redis.execute(script, List.of(key), field);
    }

    private void setFieldTtl(String key, String field, long seconds) {
        var script =
                RedisScript.of("return redis.call('HEXPIRE', KEYS[1], ARGV[2], 'FIELDS', 1, ARGV[1])[1]", Long.class);
        redis.execute(script, List.of(key), field, String.valueOf(seconds));
    }

    private static void awaitTrue(java.util.function.BooleanSupplier condition) throws InterruptedException {
        long deadline = System.nanoTime() + WsClient.WAIT.toNanos();
        while (!condition.getAsBoolean()) {
            assertThat(System.nanoTime())
                    .as("condition not met within %s", WsClient.WAIT)
                    .isLessThan(deadline);
            Thread.sleep(50);
        }
    }
}
