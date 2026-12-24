package ma.hdra.messaging.adapter.mongo;

import com.mongodb.ClientSessionOptions;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoException;
import com.mongodb.MongoWriteException;
import com.mongodb.ReadConcern;
import com.mongodb.TransactionOptions;
import com.mongodb.WriteConcern;
import com.mongodb.client.ClientSession;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReturnDocument;
import com.mongodb.client.model.Sorts;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import ma.hdra.messaging.MessageSender;
import ma.hdra.messaging.MessageSender.Result.Ack;
import ma.hdra.messaging.application.MessageRepository;
import ma.hdra.messaging.application.MessageRepository.DeleteOutcome;
import ma.hdra.messaging.application.MessageRepository.DeleteResult;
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

    /**
     * Story 6.6: no wait for the journal. A seq is worth nothing before its message is stored, and that insert comes
     * later in the same oplog, so its majority ack covers the seq too. This holds with one replica set member, as
     * deployed; with more, a failover between the two could hand a seq out twice: use {@link #DURABLE} then.
     */
    static final WriteConcern COVERED_BY_INSERT = WriteConcern.W1;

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
    public Optional<NextSeq> nextSeq(String conversationId, String senderId, Instant now) {
        var after = mongo.getCollection("conversations")
                .withWriteConcern(COVERED_BY_INSERT)
                .findOneAndUpdate(
                        new Document("_id", new ObjectId(conversationId)).append("members.userId", senderId),
                        new Document("$inc", new Document("lastSeq", 1L))
                                .append("$set", new Document("updatedAt", Date.from(now))),
                        new FindOneAndUpdateOptions()
                                .returnDocument(ReturnDocument.AFTER)
                                .projection(Projections.include("lastSeq", "members.userId")));
        // No joinedSeq filter: every member in this document joined at a lastSeq below the seq just taken.
        return Optional.ofNullable(after)
                .map(d -> new NextSeq(
                        d.get("lastSeq", Number.class).longValue(),
                        d.getList("members", Document.class).stream()
                                .map(m -> m.getString("userId"))
                                .toList()));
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
        // Story 4.4: DELETE events are filtered here, not after the read, so hidden events never shorten a page. The
        // index still bounds the scan by seq; the type is checked on the documents it walks.
        var page = new ArrayList<Message>(limit);
        mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId))
                        .append("seq", new Document("$gt", afterSeq).append("$lt", beforeSeq))
                        .append("type", new Document("$ne", MessageType.DELETE.name())))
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
                media(d.get("media", Document.class)),
                targetSeq(d),
                d.getDate("deletedAt") == null ? null : d.getDate("deletedAt").toInstant());
    }

    private static Long targetSeq(Document d) {
        var target = d.get("targetSeq", Number.class);
        return target == null ? null : target.longValue();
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

    @Override
    public Optional<Message> find(String conversationId, long seq) {
        // The unique {conversationId, seq} index (M003).
        var doc = mongo.getCollection("messages")
                .find(new Document("conversationId", new ObjectId(conversationId)).append("seq", seq))
                .first();
        return Optional.ofNullable(doc).map(d -> toMessage(conversationId, d));
    }

    /**
     * Majority commit, as every other message write ({@link #DURABLE}); operations inside carry no write concern. The
     * commit may take at most {@code maxCommitTime} on the server.
     */
    static final TransactionOptions DELETE_TRANSACTION = TransactionOptions.builder()
            .writeConcern(DURABLE)
            .maxCommitTime(2L, TimeUnit.SECONDS)
            .build();

    /** Whole transaction attempts before giving up as BUSY: at most ~140 ms of backoff between them. */
    static final int DELETE_ATTEMPTS = 4;

    /** The pause after attempt n is {@code n * DELETE_BACKOFF_MS}, plus jitter, so racers do not collide in step. */
    static final long DELETE_BACKOFF_MS = 15;

    /** Commit attempts on UnknownTransactionCommitResult (a commit that may or may not have happened). */
    static final int COMMIT_ATTEMPTS = 2;

    /** M003's name for the unique {conversationId, senderId, clientMsgId} index. */
    static final String DEDUPE_INDEX = "conversationId_senderId_clientMsgId_unique";

    /** Thrown inside the transaction to abort it: the tombstone already written there is rolled back. */
    private static final class NotMember extends RuntimeException {
        NotMember() {
            super(null, null, false, false);
        }
    }

    /**
     * Story 4.4, the first multi-document transaction (database doc §3.1 still holds: the seq comes from {@code $inc}).
     * The session comes from the template's factory and is passed to each driver call explicitly; no Spring
     * transaction manager is involved.
     *
     * <p>The retry loop is ours, not {@link ClientSession#withTransaction}'s: that one retries for up to 120 s, which
     * would hold the HTTP request as long. Here a TransientTransactionError (a WriteConflict with a concurrent delete or
     * send) reruns the whole transaction at most {@link #DELETE_ATTEMPTS} times with a short backoff, then answers
     * BUSY; an UnknownTransactionCommitResult retries the commit {@link #COMMIT_ATTEMPTS} times, then answers BUSY; any
     * other failure aborts and is thrown.
     *
     * <p>The conditional tombstone comes first and is the race guard: of two concurrent deletes, the second hits a
     * WriteConflict on the message, is retried, then matches nothing and writes nothing. It returns the message as it
     * was, so an image's store key survives the {@code $unset} for the caller to discard after the commit. The unique
     * dedupe index on the event's {@code clientMsgId} ({@code delete:<targetSeq>}) refuses a second event even so.
     * Sends may not use that prefix, but a message stored before it was reserved can hold the key: that duplicate
     * aborts the transaction and answers EVENT_KEY_TAKEN. Any other duplicate (a document already at the claimed seq,
     * which only a write outside {@code $inc} can cause) aborts it too and is thrown.
     */
    @Override
    public DeleteResult deleteForEveryone(String conversationId, long targetSeq, String senderId, Instant now) {
        try (var session = mongo.getMongoDatabaseFactory()
                .getSession(ClientSessionOptions.builder().build())) {
            return inTransaction(session, () -> deleteInTransaction(session, conversationId, targetSeq, senderId, now));
        } catch (NotMember e) {
            return DeleteResult.of(DeleteOutcome.NOT_MEMBER);
        } catch (MongoWriteException e) {
            if (e.getError().getCategory() == ErrorCategory.DUPLICATE_KEY
                    && e.getError().getMessage().contains(DEDUPE_INDEX)) {
                return DeleteResult.of(DeleteOutcome.EVENT_KEY_TAKEN);
            }
            throw e;
        }
    }

    /**
     * The retry loop of {@link #deleteForEveryone}, apart so each branch can be tested on a mocked session. A commit
     * whose result is still unknown after {@link #COMMIT_ATTEMPTS} answers BUSY too: it may have happened, and the
     * client's retry is safe because a second delete of the same message matches nothing and writes nothing.
     */
    static DeleteResult inTransaction(ClientSession session, Supplier<DeleteResult> work) {
        for (int attempt = 1; ; attempt++) {
            session.startTransaction(DELETE_TRANSACTION);
            try {
                var result = work.get();
                commit(session);
                return result;
            } catch (MongoException e) {
                abortQuietly(session);
                if (e.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) {
                    return DeleteResult.of(DeleteOutcome.BUSY);
                }
                if (!e.hasErrorLabel(MongoException.TRANSIENT_TRANSACTION_ERROR_LABEL)) {
                    throw e;
                }
                if (attempt == DELETE_ATTEMPTS) {
                    return DeleteResult.of(DeleteOutcome.BUSY);
                }
                pause(attempt);
            } catch (RuntimeException e) {
                abortQuietly(session);
                throw e;
            }
        }
    }

    private static void commit(ClientSession session) {
        for (int attempt = 1; ; attempt++) {
            try {
                session.commitTransaction();
                return;
            } catch (MongoException e) {
                if (attempt == COMMIT_ATTEMPTS
                        || !e.hasErrorLabel(MongoException.UNKNOWN_TRANSACTION_COMMIT_RESULT_LABEL)) {
                    throw e;
                }
            }
        }
    }

    /** The server may already have aborted it (a WriteConflict does); nothing to add to the original failure. */
    private static void abortQuietly(ClientSession session) {
        if (session.hasActiveTransaction()) {
            try {
                session.abortTransaction();
            } catch (MongoException ignored) {
                // the transaction is gone either way
            }
        }
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(
                    attempt * DELETE_BACKOFF_MS + ThreadLocalRandom.current().nextLong(DELETE_BACKOFF_MS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted between delete attempts", interrupted);
        }
    }

    private DeleteResult deleteInTransaction(
            ClientSession session, String conversationId, long targetSeq, String senderId, Instant now) {
        var id = new ObjectId(conversationId);
        var at = Date.from(now);
        // keyVersion goes with the body: nothing reads it once there is no ciphertext.
        var original = mongo.getCollection("messages")
                .findOneAndUpdate(
                        session,
                        new Document("conversationId", id)
                                .append("seq", targetSeq)
                                .append("senderId", senderId)
                                .append("type", new Document("$in", List.of("TEXT", "IMAGE")))
                                .append("deletedAt", new Document("$exists", false)),
                        new Document("$set", new Document("deletedAt", at))
                                .append(
                                        "$unset",
                                        new Document("bodyEnc", "")
                                                .append("keyVersion", "")
                                                .append("media", "")),
                        new FindOneAndUpdateOptions()
                                .returnDocument(ReturnDocument.BEFORE)
                                .projection(Projections.include("media.key")));
        if (original == null) {
            return DeleteResult.of(DeleteOutcome.ALREADY_DELETED);
        }
        var conversation = mongo.getCollection("conversations")
                .findOneAndUpdate(
                        session,
                        new Document("_id", id).append("members.userId", senderId),
                        new Document("$inc", new Document("lastSeq", 1L)).append("$set", new Document("updatedAt", at)),
                        new FindOneAndUpdateOptions()
                                .returnDocument(ReturnDocument.AFTER)
                                .projection(Projections.include("lastSeq")));
        if (conversation == null) {
            throw new NotMember();
        }
        long eventSeq = conversation.get("lastSeq", Number.class).longValue();
        mongo.getCollection("messages")
                .insertOne(
                        session,
                        new Document("conversationId", id)
                                .append("seq", eventSeq)
                                .append("senderId", senderId)
                                .append("clientMsgId", MessageSender.RESERVED_CLIENT_MSG_ID_PREFIX + targetSeq)
                                .append("type", MessageType.DELETE.name())
                                .append("targetSeq", targetSeq)
                                .append("createdAt", at));
        var media = original.get("media", Document.class);
        return new DeleteResult(DeleteOutcome.DELETED, media == null ? null : media.getString("key"), eventSeq);
    }
}
