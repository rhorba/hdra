package ma.hdra.messaging.application;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import ma.hdra.messaging.ConversationChanged;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import ma.hdra.users.UserDirectory;
import org.bson.types.ObjectId;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

/**
 * Story 1.2: create DIRECT and GROUP conversations, list a user's conversations; story 5.2: the summary setting; story
 * 7.1: make a member an admin, and announce every stored group change ({@link ConversationChanged}).
 */
@Service
public class ConversationService {

    private static final Logger log = LoggerFactory.getLogger(ConversationService.class);

    /** {@code created} is false when an existing DIRECT conversation was returned. */
    public record Created(Conversation conversation, boolean created) {}

    /** Enough for many admins editing one group at once; each retry re-reads and re-checks every rule. */
    static final int MAX_MEMBER_CHANGE_ATTEMPTS = 10;

    /** How many unknown ids a 400 names; the rest are counted. */
    static final int UNKNOWN_SHOWN = 10;

    private final ConversationRepository conversations;
    private final UserDirectory users;
    private final ApplicationEventPublisher events;
    private final Clock clock = Clock.systemUTC();

    ConversationService(ConversationRepository conversations, UserDirectory users, ApplicationEventPublisher events) {
        this.conversations = conversations;
        this.users = users;
        this.events = events;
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
        requireKnown(List.of(peerId));
        Instant now = clock.instant();
        var conversation = new Conversation(
                newId(),
                ConversationType.DIRECT,
                null,
                List.of(Member.founding(me, MemberRole.MEMBER, now), Member.founding(peerId, MemberRole.MEMBER, now)),
                key,
                0,
                0,
                false,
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
        requireKnown(others);
        Instant now = clock.instant();
        var members = new ArrayList<Member>(others.size() + 1);
        members.add(Member.founding(me, MemberRole.ADMIN, now));
        others.forEach(id -> members.add(Member.founding(id, MemberRole.MEMBER, now)));
        var group = conversations.insert(
                new Conversation(newId(), ConversationType.GROUP, name, members, null, 0, 0, false, now, now));
        announce(group, group);
        return group;
    }

    /**
     * ADMINs add and remove members; any member may remove only themselves (leave). A group keeps 2–256 members and
     * at least one ADMIN. Non-members get NOT_FOUND. Concurrent changes retry on a fresh read.
     */
    public Conversation changeMembers(String me, String id, List<String> add, List<String> remove) {
        Set<String> adds = new LinkedHashSet<>(add == null ? List.of() : add);
        Set<String> removes = new LinkedHashSet<>(remove == null ? List.of() : remove);
        if (adds.isEmpty() && removes.isEmpty()) {
            throw ConversationRuleException.invalid("Nothing to change: give users to add or remove.");
        }
        if (adds.stream().anyMatch(removes::contains)) {
            throw ConversationRuleException.invalid("A user cannot be both added and removed.");
        }
        boolean leaving = adds.isEmpty() && removes.equals(Set.of(me));
        for (int attempt = 0; attempt < MAX_MEMBER_CHANGE_ATTEMPTS; attempt++) {
            var conversation = conversations
                    .findById(id)
                    .filter(c -> c.member(me).isPresent())
                    .orElseThrow(ConversationRuleException::notFound);
            if (conversation.type() == ConversationType.DIRECT) {
                throw ConversationRuleException.conflict("Members of a direct conversation cannot change.");
            }
            if (!leaving && conversation.member(me).orElseThrow().role() != MemberRole.ADMIN) {
                throw ConversationRuleException.forbidden("Only a group admin can add or remove other members.");
            }
            Set<String> current = new HashSet<>();
            conversation.members().forEach(m -> current.add(m.userId()));
            Set<String> toRemove = new LinkedHashSet<>(removes);
            toRemove.retainAll(current);
            Set<String> toAdd = new LinkedHashSet<>(adds);
            toAdd.removeAll(current);
            if (toRemove.isEmpty() && toAdd.isEmpty()) {
                return conversation;
            }
            checkResultingGroup(conversation, toRemove, toAdd.size());
            // After the membership and admin checks, so only a group's admin learns which ids are unknown.
            requireKnown(toAdd);
            Instant now = clock.instant();
            // joinedSeq is stamped by the store from lastSeq in the same write; 0 here is a placeholder.
            var newMembers = toAdd.stream()
                    .map(userId -> new Member(userId, MemberRole.MEMBER, now, 0))
                    .toList();
            var changed = conversations.changeMembers(id, conversation.membersVersion(), toRemove, newMembers, now);
            if (changed.isPresent()) {
                announce(conversation, changed.get());
                return changed.get();
            }
        }
        throw ConversationRuleException.conflict("The group changed while saving; try again.");
    }

    /**
     * Story 7.1: a group ADMIN makes another member an ADMIN; someone who already is one stays so, without a write.
     * Non-members get NOT_FOUND, a DIRECT conversation CONFLICT, other members FORBIDDEN, and only then does an unknown
     * {@code userId} get NOT_FOUND. The write holds only for the member list just checked; a lost race re-reads and
     * re-checks. Logged at INFO with the admin's subject as the audit record.
     */
    public Conversation makeAdmin(String me, String id, String userId) {
        for (int attempt = 0; attempt < MAX_MEMBER_CHANGE_ATTEMPTS; attempt++) {
            var conversation = conversations
                    .findById(id)
                    .filter(c -> c.member(me).isPresent())
                    .orElseThrow(ConversationRuleException::notFound);
            if (conversation.type() == ConversationType.DIRECT) {
                throw ConversationRuleException.conflict("A direct conversation has no admins.");
            }
            if (conversation.member(me).orElseThrow().role() != MemberRole.ADMIN) {
                throw ConversationRuleException.forbidden("Only a group admin can make someone an admin.");
            }
            var member = conversation.member(userId).orElseThrow(ConversationRuleException::memberNotFound);
            if (member.role() == MemberRole.ADMIN) {
                return conversation;
            }
            var saved = conversations.makeAdmin(id, conversation.membersVersion(), userId, clock.instant());
            if (saved.isPresent()) {
                log.info("Group admin added: conversation={} admin={} by={}", conversation.id(), userId, me);
                announce(conversation, saved.get());
                return saved.get();
            }
        }
        throw ConversationRuleException.conflict("The group changed while saving; try again.");
    }

    /** The change is stored: whatever happens to the announcement, the request has succeeded. */
    private void announce(Conversation before, Conversation after) {
        var userIds = new LinkedHashSet<String>();
        before.members().forEach(m -> userIds.add(m.userId()));
        after.members().forEach(m -> userIds.add(m.userId()));
        try {
            events.publishEvent(new ConversationChanged(after.id(), userIds));
        } catch (RuntimeException e) {
            log.warn("conversation fan-out failed: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * Story 5.2: a group ADMIN turns the AI summary on or off. Non-members get NOT_FOUND, other members FORBIDDEN, a
     * DIRECT conversation CONFLICT. The same value again changes nothing and is logged as unchanged. The write
     * re-checks the admin, so one demoted or removed meanwhile is re-read and refused. Logged at INFO with the admin's
     * subject as the audit record.
     */
    public Conversation setSummaryEnabled(String me, String id, boolean enabled) {
        for (int attempt = 0; attempt < MAX_MEMBER_CHANGE_ATTEMPTS; attempt++) {
            var conversation = conversations
                    .findById(id)
                    .filter(c -> c.member(me).isPresent())
                    .orElseThrow(ConversationRuleException::notFound);
            if (conversation.type() == ConversationType.DIRECT) {
                throw ConversationRuleException.conflict("A direct conversation has no summary setting.");
            }
            if (conversation.member(me).orElseThrow().role() != MemberRole.ADMIN) {
                throw ConversationRuleException.forbidden("Only a group admin can change the summary setting.");
            }
            if (conversation.summaryEnabled() == enabled) {
                log.info(
                        "Summary setting unchanged: conversation={} summaryEnabled={} by={}",
                        conversation.id(),
                        enabled,
                        me);
                return conversation;
            }
            var saved = conversations.setSummaryEnabled(id, me, enabled, clock.instant());
            if (saved.isPresent()) {
                log.info(
                        "Summary setting saved: conversation={} summaryEnabled={} by={}",
                        saved.get().id(),
                        enabled,
                        me);
                return saved.get();
            }
        }
        throw ConversationRuleException.conflict("The group changed while saving; try again.");
    }

    /**
     * Story 3.0: a conversation only ever gains users who have signed in. The caller is not checked: every REST call
     * records its caller first. Removals are never checked, so a member who was never recorded can still be removed.
     */
    private void requireKnown(Collection<String> ids) {
        if (ids.isEmpty()) {
            return;
        }
        var unknown = users.unknown(ids);
        if (unknown.isEmpty()) {
            return;
        }
        var shown = unknown.stream().limit(UNKNOWN_SHOWN).collect(Collectors.joining(", "));
        var more = unknown.size() > UNKNOWN_SHOWN ? " and " + (unknown.size() - UNKNOWN_SHOWN) + " more" : "";
        throw ConversationRuleException.invalid("Unknown users: " + shown + more + ".");
    }

    private static void checkResultingGroup(Conversation conversation, Set<String> toRemove, int added) {
        boolean adminRemains = conversation.members().stream()
                .anyMatch(m -> m.role() == MemberRole.ADMIN && !toRemove.contains(m.userId()));
        if (!adminRemains) {
            throw ConversationRuleException.conflict("A group needs an admin: the last admin cannot leave.");
        }
        int size = conversation.members().size() - toRemove.size() + added;
        if (size < 2) {
            throw ConversationRuleException.conflict("A group needs at least two members.");
        }
        if (size > Conversation.MAX_MEMBERS) {
            throw ConversationRuleException.conflict("A group has at most " + Conversation.MAX_MEMBERS + " members.");
        }
    }

    public List<Conversation> listFor(String me, int limit) {
        return conversations.findForMember(me, limit);
    }

    private static String newId() {
        return new ObjectId().toHexString();
    }
}
