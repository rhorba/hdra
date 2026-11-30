package ma.hdra.messaging.adapter.mongo;

import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.application.ConversationRepository;
import ma.hdra.messaging.domain.Conversation;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.stereotype.Repository;

@Repository
class MongoConversationRepository implements ConversationRepository {

    private final MongoTemplate mongo;

    MongoConversationRepository(MongoTemplate mongo) {
        this.mongo = mongo;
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

    @Override
    public List<Conversation> findForMember(String userId, int limit) {
        // Served by the members.userId_updatedAt index (M003).
        var query = Query.query(Criteria.where("members.userId").is(userId))
                .with(Sort.by(Sort.Direction.DESC, "updatedAt"))
                .limit(limit);
        return mongo.find(query, Conversation.class);
    }
}
