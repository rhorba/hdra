package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Release gate 1 (test strategy): 50 concurrent senders × 20 messages → 1000 unique seqs, order kept. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class SeqOrderingIT {

    static final int SENDERS = 50;
    static final int PER_SENDER = 20;

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    @Test
    void concurrentSendersGetUniqueSeqsInSendOrder() throws Exception {
        var users = IntStream.range(0, SENDERS).mapToObj(i -> "seq-user-" + i).toList();
        KnownUsers.register(mongo, users);
        var conversationId = conversations
                .createGroup(users.get(0), "load", users.subList(1, SENDERS))
                .id();

        var start = new CountDownLatch(1);
        List<Future<List<Long>>> perSender = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (var user : users) {
                perSender.add(pool.submit(() -> {
                    start.await();
                    var seqs = new ArrayList<Long>();
                    for (int m = 0; m < PER_SENDER; m++) {
                        var result = sender.send(
                                user, "d-1", conversationId, user + "-" + m, new Content.Text("message " + m));
                        seqs.add(((Result.Ack) result).seq());
                    }
                    return seqs;
                }));
            }
            start.countDown();
        }

        var all = new ArrayList<Long>();
        for (var future : perSender) {
            var seqs = future.get();
            // Each sender sent one after another, so its seqs must rise in send order.
            assertThat(seqs).isSortedAccordingTo(Long::compare).doesNotHaveDuplicates();
            all.addAll(seqs);
        }
        assertThat(all).hasSize(SENDERS * PER_SENDER).doesNotHaveDuplicates();

        var stored = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)))
                .sort(new Document("seq", 1))
                .map(d -> d.getLong("seq"))
                .into(new ArrayList<>());
        assertThat(stored).hasSize(SENDERS * PER_SENDER).doesNotHaveDuplicates();
        var lastSeq = mongo.getCollection("conversations")
                .find(new Document("_id", new ObjectId(conversationId)))
                .first()
                .get("lastSeq", Number.class)
                .longValue();
        assertThat(lastSeq).isEqualTo(stored.getLast());
    }
}
