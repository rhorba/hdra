package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.support.FanoutReady;
import ma.hdra.support.KnownUsers;
import ma.hdra.support.StubJwt;
import ma.hdra.support.WsClient;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 2.4, risks log: a member added while others send sees exactly what was sent after they joined, in history and
 * live, with nothing from before and no gap at the boundary. It rests on single-document atomicity: the add stamps
 * {@code joinedSeq} from {@code lastSeq} in the same write that every send's {@code $inc} serialises against (database
 * doc §2, §3.6).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import({TestcontainersConfiguration.class, StubJwt.class})
class MemberJoinRaceIT {

    static final int ROUNDS = 10;
    static final int SENDERS = 3;
    static final int SENDS_EACH = 10;
    static final int ADD_AFTER_ACKS = 5;

    @Autowired
    ConversationService conversations;

    @Autowired
    MessageSender sender;

    @Autowired
    MessageHistoryService history;

    @Autowired
    ConversationMembers members;

    @Autowired
    MongoTemplate mongo;

    @Autowired
    KafkaListenerEndpointRegistry kafkaListeners;

    @LocalServerPort
    int port;

    final JsonMapper json = JsonMapper.builder().build();

    @Test
    void aMemberAddedMidStreamSeesExactlyTheMessagesAfterTheirJoin() throws Exception {
        int addedMidStream = 0;
        for (int round = 0; round < ROUNDS; round++) {
            if (oneRound("jr" + round + "-")) {
                addedMidStream++;
            }
        }
        // The add raced the sends rather than landing after the last one.
        assertThat(addedMidStream).as("rounds where sends followed the add").isPositive();
    }

    /** True when sends were still being numbered after the add. */
    private boolean oneRound(String run) throws Exception {
        FanoutReady.await(kafkaListeners);
        var admin = run + "amina";
        var senders = List.of(admin, run + "youssef", run + "salma");
        var newcomer = run + "omar";
        KnownUsers.register(mongo, admin, run + "youssef", run + "salma", newcomer);
        var conversationId = conversations
                .createGroup(admin, "Family", senders.subList(1, SENDERS))
                .id();
        var newcomerSocket = WsClient.authenticated(port, newcomer, "phone");

        var acked = new AtomicInteger();
        var highestAcked = new AtomicLong();
        var addReturned = new AtomicBoolean();
        var lowestStartedAfterAdd = new AtomicLong(Long.MAX_VALUE);
        var start = new CountDownLatch(1);
        long ackedBeforeAdd;
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var sends = new ArrayList<Future<?>>();
            for (var senderId : senders) {
                sends.add(pool.submit(() -> {
                    start.await();
                    for (int i = 0; i < SENDS_EACH; i++) {
                        boolean afterAdd = addReturned.get();
                        var result = sender.send(
                                senderId, "web", conversationId, senderId + "-" + i, new Content.Text("hi " + i));
                        assertThat(result).isInstanceOf(MessageSender.Result.Ack.class);
                        long seq = ((MessageSender.Result.Ack) result).seq();
                        highestAcked.accumulateAndGet(seq, Math::max);
                        if (afterAdd) {
                            lowestStartedAfterAdd.accumulateAndGet(seq, Math::min);
                        }
                        acked.incrementAndGet();
                    }
                    return null;
                }));
            }
            var add = pool.submit(() -> {
                start.await();
                // Stops waiting if every sender is done (a failed send), so a red run fails instead of hanging.
                while (acked.get() < ADD_AFTER_ACKS && !sends.stream().allMatch(Future::isDone)) {
                    Thread.onSpinWait();
                }
                long highestBefore = highestAcked.get();
                conversations.changeMembers(admin, conversationId, List.of(newcomer), List.of());
                addReturned.set(true);
                return highestBefore;
            });
            start.countDown();
            ackedBeforeAdd = add.get(30, TimeUnit.SECONDS);
            for (var send : sends) {
                send.get(30, TimeUnit.SECONDS);
            }
        }

        long last = SENDERS * SENDS_EACH;
        long joined = joinedSeq(conversationId, newcomer);
        assertThat(lastSeq(conversationId)).isEqualTo(last);
        // The join point is fixed by the add itself: everything acked before it started is before the join, everything
        // sent after it returned is after.
        assertThat(joined).as("acked before the add began").isGreaterThanOrEqualTo(ackedBeforeAdd);
        assertThat(joined).as("first send begun after the add returned").isLessThan(lowestStartedAfterAdd.get());
        assertThat(ackedBeforeAdd).isGreaterThanOrEqualTo(ADD_AFTER_ACKS);
        var after = LongStream.rangeClosed(joined + 1, last).boxed().toList();

        // History: exactly (joined, last], newest first, no gap; an original member still sees all of it.
        assertThat(seqsInHistory(newcomer, conversationId)).isEqualTo(after.reversed());
        assertThat(seqsInHistory(admin, conversationId))
                .isEqualTo(LongStream.rangeClosed(1, last).boxed().toList().reversed());

        // Fan-out: the newcomer is a recipient of a message exactly when it came after the join.
        for (long seq = 1; seq <= last; seq++) {
            assertThat(members.recipientsOf(conversationId, seq).contains(newcomer))
                    .as("newcomer joined at %d, recipient of seq %d", joined, seq)
                    .isEqualTo(seq > joined);
        }

        // Live: the same set reaches the newcomer's socket, nothing from before the join.
        var pushed = new TreeSet<Long>();
        while (pushed.size() < after.size()) {
            var frame = json.readTree(newcomerSocket.nextMatching(f -> f.contains("\"type\":\"msg\""), WsClient.WAIT));
            assertThat(frame.get("conversationId").asString()).isEqualTo(conversationId);
            assertThat(pushed.add(frame.get("seq").asLong())).as("pushed once").isTrue();
        }
        newcomerSocket.assertNone(f -> f.contains("\"type\":\"msg\""), Duration.ofMillis(300));
        assertThat(pushed).containsExactlyElementsOf(after);
        newcomerSocket.close();
        return joined < last;
    }

    private List<Long> seqsInHistory(String userId, String conversationId) {
        return history.page(userId, conversationId, null, 100).messages().stream()
                .map(MessageHistoryService.Entry::seq)
                .toList();
    }

    private Document conversation(String conversationId) {
        return mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first();
    }

    private long lastSeq(String conversationId) {
        return conversation(conversationId).get("lastSeq", Number.class).longValue();
    }

    private long joinedSeq(String conversationId, String userId) {
        return conversation(conversationId).getList("members", Document.class).stream()
                .filter(m -> userId.equals(m.getString("userId")))
                .findFirst()
                .orElseThrow()
                .get("joinedSeq", Number.class)
                .longValue();
    }
}
