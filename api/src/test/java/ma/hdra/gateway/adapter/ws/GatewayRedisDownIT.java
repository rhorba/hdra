package ma.hdra.gateway.adapter.ws;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;

import java.time.Duration;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.shared.ratelimit.RateLimiter;
import ma.hdra.shared.ratelimit.UnreachableRateLimitRedis;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Story 2.1: with Redis unreachable, live pushes degrade but the socket keeps working (system design §failures). Story
 * 4.3: the send limit fails open onto this node's buckets too, and the device cap lets the socket in.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, StubJwt.class, UnreachableRateLimitRedis.class})
class GatewayRedisDownIT {

    @LocalServerPort
    int port;

    @MockitoBean
    RouteTable routes;

    @Autowired
    ConversationService conversations;

    @BeforeEach
    void redisIsDown() {
        // Story 3.0: only users who have signed in can be put in a conversation.
        KnownUsers.register(mongo, "rd-amina", "rd-youssef");
        var down = new RedisConnectionFailureException("redis down");
        doThrow(down).when(routes).claim(any(), any());
        doThrow(down).when(routes).assign(any(), any());
        doThrow(down).when(routes).release(any(), any());
    }

    @Autowired
    MongoTemplate mongo;

    @Autowired
    RateLimiter rateLimiter;

    @Test
    void authPingAndSendStillWorkAndCloseIsClean() throws Exception {
        var conversationId = conversations
                .startDirect("rd-amina", "rd-youssef")
                .conversation()
                .id();
        // Story 4.3: the device cap cannot be checked, so the claim fails open and the socket is authenticated.
        var phone = WsClient.authenticated(port, "rd-amina", "phone");

        phone.send("{\"type\":\"ping\"}");
        assertThat(phone.next()).isEqualTo("{\"type\":\"pong\"}");
        phone.send("{\"type\":\"send\",\"clientMsgId\":\"m-1\",\"conversationId\":\"" + conversationId
                + "\",\"messageType\":\"TEXT\",\"body\":\"still works\"}");
        assertThat(phone.next()).contains("\"ack\"").contains("m-1");
        // Story 4.3: the send limit failed open onto this node's bucket.
        assertThat(rateLimiter.fallbacks()).isPositive();

        phone.close();
    }

    @Test
    void aSlowRedisDoesNotDelayAuthenticatedOrPong() throws Exception {
        doAnswer(call -> {
                    Thread.sleep(3_000); // a hung Redis, until the client timeout
                    return null;
                })
                .when(routes)
                .assign(any(), any());

        long start = System.nanoTime();
        var phone = WsClient.authenticated(port, "rd-salma", "phone");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(2));

        Thread.sleep(3_200); // the auth-time route write is over
        start = System.nanoTime();
        phone.send("{\"type\":\"ping\"}");
        assertThat(phone.next(Duration.ofSeconds(1))).isEqualTo("{\"type\":\"pong\"}");
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        phone.close();
    }
}
