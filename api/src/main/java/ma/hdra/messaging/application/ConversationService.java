package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/** Story 1.2: create DIRECT and GROUP conversations, list a user's conversations. */
@Service
public class ConversationService {

    /** {@code created} is false when an existing DIRECT conversation was returned. */
    public record Created(Conversation conversation, boolean created) {}

    private final ConversationRepository conversations;
    private final Clock clock = Clock.systemUTC();

    ConversationService(ConversationRepository conversations) {
        this.conversations = conversations;
    }

    /** Idempotent: one DIRECT conversation per pair, even when both users start it at the same moment. */
    public Created startDirect(String me, String peerId) {
        if (peerId == null || peerId.isBlank()) {
            throw ConversationRuleException.invalid("A direct conversation needs a peerId.");
        }
        if (peerId.equals(me)) {
            throw ConversationRuleException.invalid("You cannot start a direct conversation with yourself.");
        }
        String key = Conversation.directKey(me, peerId);
        var existing = conversations.findByDirectKey(key);
        if (existing.isPresent()) {
            return new Created(existing.get(), false);
        }
        Instant now = clock.instant();
        var conversation = new Conversation(
                newId(),
                ConversationType.DIRECT,
                null,
                List.of(new Member(me, MemberRole.MEMBER, now), new Member(peerId, MemberRole.MEMBER, now)),
                key,
                0,
                now,
                now);
        try {
            return new Created(conversations.insert(conversation), true);
        } catch (ConversationRepository.DirectConversationExists raceLost) {
            return new Created(conversations.findByDirectKey(key).orElseThrow(() -> raceLost), false);
        }
    }

    /** The creator becomes ADMIN; duplicates and the creator in {@code memberIds} are ignored. */
    public Conversation createGroup(String me, String title, List<String> memberIds) {
        String name = title == null ? "" : title.strip();
        if (name.isEmpty()) {
            throw ConversationRuleException.invalid("A group needs a title.");
        }
        if (name.length() > Conversation.MAX_TITLE) {
            throw ConversationRuleException.invalid(
                    "A group title is at most " + Conversation.MAX_TITLE + " characters.");
        }
        var others = new LinkedHashSet<>(memberIds == null ? List.<String>of() : memberIds);
        others.remove(me);
        if (others.isEmpty()) {
            throw ConversationRuleException.invalid("A group needs at least one other member.");
        }
        if (others.size() + 1 > Conversation.MAX_MEMBERS) {
            throw ConversationRuleException.invalid("A group has at most " + Conversation.MAX_MEMBERS + " members.");
        }
        Instant now = clock.instant();
        var members = new ArrayList<Member>(others.size() + 1);
        members.add(new Member(me, MemberRole.ADMIN, now));
        others.forEach(id -> members.add(new Member(id, MemberRole.MEMBER, now)));
        return conversations.insert(
                new Conversation(newId(), ConversationType.GROUP, name, members, null, 0, now, now));
    }

    public List<Conversation> listFor(String me, int limit) {
        return conversations.findForMember(me, limit);
    }

    private static String newId() {
        return new ObjectId().toHexString();
    }
}
