package ma.hdra.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import ma.hdra.TestcontainersConfiguration;
import ma.hdra.messaging.MessageSender.Content;
import ma.hdra.messaging.MessageSender.Result;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.support.KnownUsers;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Release gate 2 (test strategy): one clientMsgId sent 5× gives 1 stored message and 5 identical acks. */
@Import(TestcontainersConfiguration.class)
@SpringBootTest
class DedupeIT {

    @Autowired
    MessageSender sender;

    @Autowired
    ConversationService conversations;

    @Autowired
    MongoTemplate mongo;

    /** Story 3.0: only users who have signed in can be put in a conversation. */
    @BeforeEach
    void knownUsers() {
        KnownUsers.register(mongo, "dd-a", "dd-b", "dp-a", "dp-b", "dx-a", "dx-b");
    }

    @Test
    void sequentialRetriesReturnTheOriginalAck() {
        var conversationId =
                conversations.startDirect("dd-a", "dd-b").conversation().id();

        var acks = new ArrayList<Result>();
        for (int i = 0; i < 5; i++) {
            acks.add(sender.send("dd-a", "phone", conversationId, "m-1", new Content.Text("hi")));
        }

        assertThat(acks).hasSize(5).allMatch(Result.Ack.class::isInstance).containsOnly(acks.getFirst());
        assertThat(stored(conversationId, "dd-a", "m-1")).isEqualTo(1);
    }

    @Test
    void parallelRetriesReturnTheOriginalAck() throws Exception {
        var conversationId =
                conversations.startDirect("dp-a", "dp-b").conversation().id();

        var start = new CountDownLatch(1);
        List<Future<Result>> futures = new ArrayList<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 5; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return sender.send("dp-a", "phone", conversationId, "m-1", new Content.Text("hi"));
                }));
            }
            start.countDown();
        }

        var acks = new ArrayList<Result>();
        for (var future : futures) {
            acks.add(future.get());
        }
        assertThat(acks).allMatch(Result.Ack.class::isInstance).containsOnly(acks.getFirst());
        assertThat(stored(conversationId, "dp-a", "m-1")).isEqualTo(1);
    }

    @Test
    void theSameClientMsgIdFromAnotherSenderIsAnotherMessage() {
        var conversationId =
                conversations.startDirect("dx-a", "dx-b").conversation().id();

        var fromA = (Result.Ack) sender.send("dx-a", "phone", conversationId, "m-1", new Content.Text("hi"));
        var fromB = (Result.Ack) sender.send("dx-b", "phone", conversationId, "m-1", new Content.Text("hi"));

        assertThat(fromB.seq()).isNotEqualTo(fromA.seq());
    }

    private long stored(String conversationId, String senderId, String clientMsgId) {
        return mongo.getCollection("messages")
                .countDocuments(new Document("conversationId", new ObjectId(conversationId))
                        .append("senderId", senderId)
                        .append("clientMsgId", clientMsgId));
    }
}
