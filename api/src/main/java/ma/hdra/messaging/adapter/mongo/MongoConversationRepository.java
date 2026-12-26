package ma.hdra.messaging.adapter.mongo;

import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.ReturnDocument;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import ma.hdra.messaging.application.ConversationRepository;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import org.bson.Document;
import org.bson.types.ObjectId;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

@Repository
class MongoConversationRepository implements ConversationRepository {

    private static final String COLLECTION = "conversations";

    private final MongoTemplate mongo;

    MongoConversationRepository(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public Optional<Conversation> findById(String id) {
        if (!ObjectId.isValid(id)) {
            return Optional.empty();
        }
        return Optional.ofNullable(mongo.findById(new ObjectId(id), Conversation.class));
    }

    @Override
    public Optional<Conversation> findByDirectKey(String directKey) {
        return Optional.ofNullable(
                mongo.findOne(Query.query(Criteria.where("directKey").is(directKey)), Conversation.class));
    }

    @Override
    public Conversation insert(Conversation conversation) {
        try {
            return mongo.insert(conversation);
        } catch (DuplicateKeyException e) {
            // Only directKey_unique_sparse can collide: ids are fresh ObjectIds.
            throw new DirectConversationExists(e);
        }
    }

    /**
     * One pipeline update: filter out removed members, append new ones, bump the version. A pipeline (not
     * {@code $set members}) keeps fields other modules store on member subdocuments; {@code $literal} keeps user ids
     * from ever being read as expressions. New members get {@code joinedSeq = $lastSeq}, read by the same atomic
     * write that adds them: sends {@code $inc} the same document, so no message lands between the two.
     */
    @Override
    public Optional<Conversation> changeMembers(
            String id, long expectedVersion, Set<String> remove, List<Member> add, Instant now) {
        var filter = atVersion(id, expectedVersion);
        var kept = new Document(
                "$filter",
                new Document("input", "$members")
                        .append("as", "m")
                        .append(
                                "cond",
                                new Document(
                                        "$not",
                                        List.of(new Document(
                                                "$in",
                                                List.of(
                                                        "$$m.userId",
                                                        new Document("$literal", List.copyOf(remove))))))));
        var literal = new Document(
                "$literal",
                add.stream()
                        .map(m -> new Document("userId", m.userId())
                                .append("role", m.role().name())
                                .append("joinedAt", Date.from(m.joinedAt())))
                        .toList());
        var added = new Document(
                "$map",
                new Document("input", literal)
                        .append("as", "a")
                        .append(
                                "in",
                                new Document(
                                        "$mergeObjects",
                                        List.of(
                                                "$$a",
                                                new Document(
                                                        "joinedSeq",
                                                        new Document("$ifNull", Arrays.asList("$lastSeq", 0L)))))));
        var set = new Document("members", new Document("$concatArrays", List.of(kept, added)))
                .append(
                        "membersVersion",
                        new Document(
                                "$add", List.of(new Document("$ifNull", Arrays.asList("$membersVersion", 0L)), 1L)))
                .append("updatedAt", Date.from(now));
        Document after = mongo.getCollection(COLLECTION)
                .findOneAndUpdate(
                        filter,
                        List.of(new Document("$set", set)),
                        new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(after).map(d -> mongo.getConverter().read(Conversation.class, d));
    }

    /** {@code members.userId} in the filter makes {@code members.$} that member's subdocument. */
    @Override
    public Optional<Conversation> makeAdmin(String id, long expectedVersion, String userId, Instant now) {
        var filter = atVersion(id, expectedVersion).append("members.userId", userId);
        var update = new Document(
                        "$set",
                        new Document("members.$.role", MemberRole.ADMIN.name()).append("updatedAt", Date.from(now)))
                .append("$inc", new Document("membersVersion", 1L));
        Document after = mongo.getCollection(COLLECTION)
                .findOneAndUpdate(filter, update, new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(after).map(d -> mongo.getConverter().read(Conversation.class, d));
    }

    /** The compare-and-set filter of every member change. */
    private static Document atVersion(String id, long expectedVersion) {
        return new Document("_id", new ObjectId(id))
                .append(
                        "membersVersion",
                        expectedVersion == 0
                                ? new Document("$in", Arrays.asList(0L, null)) // absent on documents before 1.2
                                : expectedVersion);
    }

    /**
     * One {@code $set} of the flag and {@code updatedAt}, guarded in the filter: still a GROUP and the caller still an
     * ADMIN ({@code $elemMatch}, so the userId and the role belong to the same member).
     */
    @Override
    public Optional<Conversation> setSummaryEnabled(String id, String adminId, boolean enabled, Instant now) {
        if (!ObjectId.isValid(id)) {
            return Optional.empty();
        }
        var filter = new Document("_id", new ObjectId(id))
                .append("type", ConversationType.GROUP.name())
                .append(
                        "members",
                        new Document(
                                "$elemMatch", new Document("userId", adminId).append("role", MemberRole.ADMIN.name())));
        var set = new Document("summaryEnabled", enabled).append("updatedAt", Date.from(now));
        Document after = mongo.getCollection(COLLECTION)
                .findOneAndUpdate(
                        filter,
                        new Document("$set", set),
                        new FindOneAndUpdateOptions().returnDocument(ReturnDocument.AFTER));
        return Optional.ofNullable(after).map(d -> mongo.getConverter().read(Conversation.class, d));
    }

    @Override
    public boolean advanceCursors(String id, String userId, long upToSeq, boolean read) {
        if (!ObjectId.isValid(id)) {
            return false;
        }
        // members.userId in the filter makes members.$ this user's subdocument; the lastSeq bound keeps a client from
        // marking messages read before they exist.
        var filter = new Document("_id", new ObjectId(id))
                .append("members.userId", userId)
                .append("lastSeq", new Document("$gte", upToSeq));
        var max = new Document("members.$.lastDeliveredSeq", upToSeq);
        if (read) {
            max.append("members.$.lastReadSeq", upToSeq);
        }
        // $max that changes nothing reports modifiedCount 0: a repeated or late receipt is not an advance.
        return mongo.getCollection(COLLECTION)
                        .updateOne(filter, new Document("$max", max))
                        .getModifiedCount()
                > 0;
    }

    @Override
    public List<Conversation> findForMember(String userId, int limit) {
        // Served by the members.userId_updatedAt index (M003).
        var query = Query.query(Criteria.where("members.userId").is(userId))
                .with(Sort.by(Sort.Direction.DESC, "updatedAt"))
                .limit(limit);
        return mongo.find(query, Conversation.class);
    }

    @Override
    public List<SyncView> findSyncViews(String userId, int limit) {
        // Same index as findForMember; the projection leaves titles and roles behind.
        var views = new ArrayList<SyncView>();
        mongo.getCollection(COLLECTION)
                .find(new Document("members.userId", userId))
                .projection(new Document("lastSeq", 1)
                        .append("members.userId", 1)
                        .append("members.joinedSeq", 1)
                        .append("members.lastDeliveredSeq", 1)
                        .append("members.lastReadSeq", 1))
                .sort(new Document("updatedAt", -1))
                .limit(limit)
                .forEach(d -> views.add(new SyncView(
                        d.getObjectId("_id").toHexString(),
                        longOr(d, "lastSeq", 0L),
                        d.getList("members", Document.class).stream()
                                .map(m -> new MemberCursors(
                                        m.getString("userId"),
                                        longOr(m, "joinedSeq", 0L), // absent only before M005: means 0
                                        longOr(m, "lastDeliveredSeq", null),
                                        longOr(m, "lastReadSeq", null)))
                                .toList())));
        return views;
    }

    @Override
    public Optional<MemberCursors> findCursors(String id, String userId) {
        if (!ObjectId.isValid(id)) {
            return Optional.empty();
        }
        // members.$ projects only the member the filter matched.
        var found = mongo.getCollection(COLLECTION)
                .find(new Document("_id", new ObjectId(id)).append("members.userId", userId))
                .projection(new Document("members.$", 1))
                .first();
        if (found == null) {
            return Optional.empty();
        }
        var m = found.getList("members", Document.class).getFirst();
        return Optional.of(new MemberCursors(
                userId,
                longOr(m, "joinedSeq", 0L),
                longOr(m, "lastDeliveredSeq", null),
                longOr(m, "lastReadSeq", null)));
    }

    private static Long longOr(Document d, String field, Long absent) {
        var n = d.get(field, Number.class);
        // Long.valueOf, not longValue(): a mixed ternary would unbox a null "absent".
        return n == null ? absent : Long.valueOf(n.longValue());
    }
}
