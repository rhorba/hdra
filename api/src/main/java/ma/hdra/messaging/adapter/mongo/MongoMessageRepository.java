package ma.hdra.messaging.adapter.mongo;

import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.WriteConcern;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.TimeUnit;
import ma.hdra.messaging.MessageSender.Result.Ack;
import ma.hdra.messaging.application.MessageRepository;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageMedia;
import ma.hdra.messaging.domain.MessageType;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.ObjectId;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** ADR-3: the atomic operations go straight to the driver collection, with the exact filters the indexes serve. */
@Repository
class MongoMessageRepository implements MessageRepository {

    /** Without a timeout a lost majority would stall the send forever; this turns it into UNAVAILABLE instead. */
    static final WriteConcern DURABLE = WriteConcern.MAJORITY.withWTimeout(5, TimeUnit.SECONDS);

    private final MongoTemplate mongo;

    MongoMessageRepository(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public Optional<Ack> findAck(String conversationId, String senderId, String clientMsgId) {
        // Served by the unique {conversationId, senderId, clientMsgId} index (M003). Majority read: a retry must
        // never be acked with a write that is not yet durable and could still roll back (database doc §3.2).
        var doc = mongo.getCollection("messages")
                .withReadConcern(ReadConcern.MAJORITY)
                .find(new Document("conversationId", new ObjectId(conversationId))
                        .append("senderId", senderId)
                        .append("clientMsgId", clientMsgId))
                .projection(Projections.include("seq", "createdAt"))
                .first();
        return Optional.ofNullable(doc)
                .map(d -> new Ack(
                        d.get("seq", Number.class).longValue(),
                        d.getDate("createdAt").toInstant()));
    }

    static final int ORIGINAL_ACK_ATTEMPTS = 20;
    static final long ORIGINAL_ACK_PAUSE_MS = 25;

    private Optional<Ack> awaitOriginalAck(Message message) {
        for (int attempt = 0; attempt < ORIGINAL_ACK_ATTEMPTS; attempt++) {
            var ack = findAck(message.conversationId(), message.senderId(), message.clientMsgId());
            if (ack.isPresent()) {
                return ack;
            }
            try {
                Thread.sleep(ORIGINAL_ACK_PAUSE_MS);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        return Optional.empty();
    }

    @Override
    public OptionalLong nextSeq(String conversationId, String senderId, Instant now) {
        var after = mongo.getCollection("conversations")
                .findOneAndUpdate(
                        new Document("_id", new ObjectId(conversationId)).append("members.userId", senderId),
                        new Document("$inc", new Document("lastSeq", 1L))
                                .append("$set", new Document("updatedAt", Date.from(now))),
                        new FindOneAndUpdateOptions()
                                .returnDocument(ReturnDocument.AFTER)
                                .projection(Projections.include("lastSeq")));
        return after == null
                ? OptionalLong.empty()
                : OptionalLong.of(after.get("lastSeq", Number.class).longValue());
    }

    @Override
    public List<Message> findAfter(String conversationId, long afterSeq, int limit) {
        // The same {conversationId: 1, seq: -1} index, walked forward.
        var found = new ArrayList<Message>(limit);
        mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId))
                        .append("seq", new Document("$gt", afterSeq)))
                .sort(Sorts.ascending("seq"))
                .limit(limit)
                .forEach(d -> found.add(toMessage(conversationId, d)));
        return found;
    }

    @Override
    public List<Message> findPage(String conversationId, long afterSeq, long beforeSeq, int limit) {
        // Served by the unique {conversationId: 1, seq: -1} index (M003): an index range scan, no in-memory sort.
        // M002 does not require bodyEnc or keyVersion: a document missing them reads as an empty body under key
        // version 0, which the cipher refuses, so it surfaces as unreadable instead of failing the page.
        var page = new ArrayList<Message>(limit);
        mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId))
                        .append("seq", new Document("$gt", afterSeq).append("$lt", beforeSeq)))
                .sort(Sorts.descending("seq"))
                .limit(limit)
                .forEach(d -> page.add(toMessage(conversationId, d)));
        return page;
    }

    private static Message toMessage(String conversationId, Document d) {
        return new Message(
                conversationId,
                d.get("seq", Number.class).longValue(),
                d.getString("senderId"),
                d.getString("senderDeviceId"),
                d.getString("clientMsgId"),
                MessageType.valueOf(d.getString("type")),
                bodyEnc(d),
                keyVersion(d),
                d.getDate("createdAt").toInstant(),
                media(d.get("media", Document.class)));
    }

    /** M008 requires every field but {@code thumbKey} whenever {@code media} is present. */
    private static MessageMedia media(Document m) {
        if (m == null) {
            return null;
        }
        return new MessageMedia(
                m.getString("key"),
                m.getString("mime"),
                m.get("size", Number.class).longValue(),
                m.get("w", Number.class).intValue(),
                m.get("h", Number.class).intValue(),
                m.getString("thumbKey"),
                MessageMedia.Status.valueOf(m.getString("status")));
    }

    /** {@code thumbKey} is left out until there is one: M008 types it as a string, so null would fail validation. */
    private static Document mediaDocument(MessageMedia media) {
        var doc = new Document("key", media.key())
                .append("mime", media.mime())
                .append("size", media.size())
                .append("w", media.w())
                .append("h", media.h())
                .append("status", media.status().name());
        if (media.thumbKey() != null) {
            doc.append("thumbKey", media.thumbKey());
        }
        return doc;
    }

    /** Int32 as written by insert, but read as any number so a hand-written Int64 cannot fail the page. */
    private static int keyVersion(Document d) {
        var version = d.get("keyVersion", Number.class);
        return version == null ? 0 : version.intValue();
    }

    private static byte[] bodyEnc(Document d) {
        var binary = d.get("bodyEnc", Binary.class);
        return binary == null ? new byte[0] : binary.getData();
    }

    @Override
    public boolean completeMedia(String conversationId, long seq, int w, int h, String thumbKey) {
        return settleMedia(
                conversationId,
                seq,
                new Document("media.w", w)
                        .append("media.h", h)
                        .append("media.thumbKey", thumbKey)
                        .append("media.status", MessageMedia.Status.READY.name()));
    }

    @Override
    public boolean failMedia(String conversationId, long seq) {
        return settleMedia(conversationId, seq, new Document("media.status", MessageMedia.Status.FAILED.name()));
    }

    /**
     * One conditional update on the unique {conversationId, seq} index (M003): the {@code media.status: PENDING} filter
     * makes a replay a no-op, so READY and FAILED are final. Int32 w/h and a string thumbKey keep M008 satisfied.
     */
    private boolean settleMedia(String conversationId, long seq, Document set) {
        var filter = new Document("conversationId", new ObjectId(conversationId))
                .append("seq", seq)
                .append("media.status", MessageMedia.Status.PENDING.name());
        return mongo.getCollection("messages")
                        .withWriteConcern(DURABLE)
                        .updateOne(filter, new Document("$set", set))
                        .getModifiedCount()
                == 1;
    }

    @Override
    public Ack insert(Message message) {
        var doc = new Document("conversationId", new ObjectId(message.conversationId()))
                .append("seq", message.seq())
                .append("senderId", message.senderId())
                .append("senderDeviceId", message.senderDeviceId())
                .append("clientMsgId", message.clientMsgId())
                .append("type", message.type().name())
                .append("bodyEnc", new Binary(message.bodyEnc()))
                .append("keyVersion", message.keyVersion())
                .append("createdAt", Date.from(message.createdAt()));
        if (message.media() != null) {
            doc.append("media", mediaDocument(message.media()));
        }
        try {
            mongo.getCollection("messages").withWriteConcern(DURABLE).insertOne(doc);
            return new Ack(message.seq(), message.createdAt());
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
            // A retry raced the first insert: answer with the original. Its seq stays a gap (database doc §3.5).
            // The original may be applied but not yet majority-committed, so look again briefly before giving up.
            return awaitOriginalAck(message).orElseThrow(() -> e);
        }
    }
}
