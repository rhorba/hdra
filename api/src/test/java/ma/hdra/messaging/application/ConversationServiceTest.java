package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import ma.hdra.messaging.ConversationChanged;
import ma.hdra.messaging.application.ConversationRepository.MemberCursors;
import ma.hdra.messaging.application.ConversationRuleException.Kind;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import ma.hdra.users.UserDirectory;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Story 5.2: only a group's ADMIN turns the AI summary on or off; outsiders get the same 404 as everywhere else. Story
 * 7.1: making an admin under concurrent changes, and what is announced.
 */
class ConversationServiceTest {

    static final Instant CREATED = Instant.parse("2026-01-01T10:00:00Z");

    final Map<String, Conversation> stored = new HashMap<>();
    final List<String> writes = new ArrayList<>();
    /** Applied to the stored conversation just before the next guarded write, as if another request got there first. */
    Runnable beforeNextWrite;

    final List<Object> events = new ArrayList<>();

    final ConversationService service = new ConversationService(new FakeConversations(), new NoUsers(), events::add);

    @Test
    void newConversationsStartWithTheSummaryOff() {
        var group = service.createGroup("amina", "Family", List.of("youssef"));
        var direct = service.startDirect("amina", "youssef").conversation();

        assertThat(group.summaryEnabled()).isFalse();
        assertThat(direct.summaryEnabled()).isFalse();
    }

    @Test
    void anAdminTurnsTheSummaryOnAndOff() {
        var id = group();

        var on = service.setSummaryEnabled("amina", id, true);
        assertThat(on.summaryEnabled()).isTrue();
        assertThat(on.updatedAt()).isAfter(CREATED);
        assertThat(stored.get(id).summaryEnabled()).isTrue();

        assertThat(service.setSummaryEnabled("amina", id, false).summaryEnabled())
                .isFalse();
        assertThat(writes).containsExactly(id + "=true", id + "=false");
    }

    @Test
    void theSameValueAgainSucceedsWithoutAWrite() {
        var id = group();
        service.setSummaryEnabled("amina", id, true);

        assertThat(service.setSummaryEnabled("amina", id, true).summaryEnabled())
                .isTrue();
        assertThat(service.setSummaryEnabled("amina", group(), false).summaryEnabled())
                .isFalse();
        assertThat(writes).containsExactly(id + "=true");
    }

    @Test
    void aMemberWhoIsNotAnAdminIsForbidden() {
        var id = group();

        assertThatThrownBy(() -> service.setSummaryEnabled("youssef", id, true))
                .isInstanceOf(ConversationRuleException.class)
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.FORBIDDEN);
        assertThat(writes).isEmpty();
    }

    @Test
    void aDirectConversationIsAConflict() {
        var id = service.startDirect("amina", "youssef").conversation().id();

        assertThatThrownBy(() -> service.setSummaryEnabled("amina", id, true))
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.CONFLICT);
        assertThat(writes).isEmpty();
    }

    @Test
    void outsidersUnknownAndMalformedIdsAllGetNotFound() {
        var id = group();

        for (var attempt : List.of(
                List.of("stranger", id), List.of("amina", new ObjectId().toHexString()), List.of("amina", "nope"))) {
            assertThatThrownBy(() -> service.setSummaryEnabled(attempt.get(0), attempt.get(1), true))
                    .as("%s", attempt)
                    .isInstanceOf(ConversationRuleException.class)
                    .hasMessage("Conversation not found.")
                    .extracting(e -> ((ConversationRuleException) e).kind())
                    .isEqualTo(Kind.NOT_FOUND);
        }
        assertThat(writes).isEmpty();
    }

    @Test
    void anAdminDemotedBetweenTheReadAndTheWriteIsForbidden() {
        var id = group();
        beforeNextWrite = () -> stored.computeIfPresent(id, (k, c) -> withRole(c, "amina", MemberRole.MEMBER));

        assertThatThrownBy(() -> service.setSummaryEnabled("amina", id, true))
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.FORBIDDEN);
        assertThat(stored.get(id).summaryEnabled()).isFalse();
    }

    @Test
    void anAdminRemovedBetweenTheReadAndTheWriteGetsNotFound() {
        var id = group();
        beforeNextWrite = () -> stored.computeIfPresent(id, (k, c) -> without(c, "amina"));

        assertThatThrownBy(() -> service.setSummaryEnabled("amina", id, true))
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.NOT_FOUND);
    }

    // --- story 7.1 ------------------------------------------------------------------------------------------------

    @Test
    void anAdminDemotedBetweenTheReadAndTheWriteCannotMakeAnAdmin() {
        var id = group();
        beforeNextWrite = () -> stored.computeIfPresent(id, (k, c) -> withRole(c, "amina", MemberRole.MEMBER));

        assertThatThrownBy(() -> service.makeAdmin("amina", id, "youssef"))
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.FORBIDDEN);
        assertThat(events).isEmpty();
    }

    @Test
    void aMemberWhoLeftBetweenTheReadAndTheWriteIsNotMadeAnAdmin() {
        var id = group();
        beforeNextWrite = () -> stored.computeIfPresent(id, (k, c) -> without(c, "youssef"));

        assertThatThrownBy(() -> service.makeAdmin("amina", id, "youssef"))
                .hasMessage("That user is not in this group.")
                .extracting(e -> ((ConversationRuleException) e).kind())
                .isEqualTo(Kind.NOT_FOUND);
        assertThat(events).isEmpty();
    }

    @Test
    void anotherChangeWinningTheRaceIsRetriedAndAnnouncedOnce() {
        var id = group();
        beforeNextWrite = () -> stored.computeIfPresent(id, (k, c) -> without(c, "salma"));

        var changed = service.makeAdmin("amina", id, "youssef");

        assertThat(changed.member("youssef").orElseThrow().role()).isEqualTo(MemberRole.ADMIN);
        assertThat(events).containsExactly(new ConversationChanged(id, Set.of("amina", "youssef")));
    }

    @Test
    void aNewGroupIsAnnouncedToEveryMemberAndADirectChatToNobody() {
        service.startDirect("amina", "youssef");
        assertThat(events).isEmpty();

        var group = service.createGroup("amina", "Family", List.of("youssef"));

        assertThat(events).containsExactly(new ConversationChanged(group.id(), Set.of("amina", "youssef")));
    }

    @Test
    void aMemberChangeIsAnnouncedToTheMembersBeforeAndAfterIt() {
        var id = group();

        service.changeMembers("amina", id, List.of("karim"), List.of("salma"));

        assertThat(events).containsExactly(new ConversationChanged(id, Set.of("amina", "youssef", "salma", "karim")));
    }

    @Test
    void aRequestThatChangesNothingIsNotAnnounced() {
        var id = group();

        service.changeMembers("amina", id, List.of("youssef"), List.of("nobody"));
        service.makeAdmin("amina", id, "amina");

        assertThat(events).isEmpty();
        assertThat(stored.get(id).membersVersion()).isZero();
    }

    @Test
    void aFailingAnnouncementDoesNotFailTheRequest() {
        var failing = new ConversationService(new FakeConversations(), new NoUsers(), event -> {
            throw new IllegalStateException("no listener");
        });

        var group = failing.createGroup("amina", "Family", List.of("youssef"));

        assertThat(stored).containsKey(group.id());
    }

    // --- helpers --------------------------------------------------------------------------------------------------

    /** amina (ADMIN), youssef and salma, created at {@link #CREATED}. */
    private String group() {
        var id = new ObjectId().toHexString();
        stored.put(
                id,
                new Conversation(
                        id,
                        ConversationType.GROUP,
                        "Family",
                        List.of(
                                Member.founding("amina", MemberRole.ADMIN, CREATED),
                                Member.founding("youssef", MemberRole.MEMBER, CREATED),
                                Member.founding("salma", MemberRole.MEMBER, CREATED)),
                        null,
                        0,
                        0,
                        false,
                        CREATED,
                        CREATED));
        return id;
    }

    private static Conversation withRole(Conversation c, String userId, MemberRole role) {
        var members = c.members().stream()
                .map(m -> m.userId().equals(userId) ? new Member(m.userId(), role, m.joinedAt(), m.joinedSeq()) : m)
                .toList();
        return withMembers(c, members, c.updatedAt());
    }

    private static Conversation without(Conversation c, String userId) {
        return withMembers(
                c, c.members().stream().filter(m -> !m.userId().equals(userId)).toList(), c.updatedAt());
    }

    /** Any member change moves {@code membersVersion}, as in the store. */
    private static Conversation withMembers(Conversation c, List<Member> members, Instant updatedAt) {
        return new Conversation(
                c.id(),
                c.type(),
                c.title(),
                members,
                c.directKey(),
                c.lastSeq(),
                c.membersVersion() + 1,
                c.summaryEnabled(),
                c.createdAt(),
                updatedAt);
    }

    private static Conversation copy(Conversation c, List<Member> members, boolean summaryEnabled, Instant updatedAt) {
        return new Conversation(
                c.id(),
                c.type(),
                c.title(),
                members,
                c.directKey(),
                c.lastSeq(),
                c.membersVersion(),
                summaryEnabled,
                c.createdAt(),
                updatedAt);
    }

    final class FakeConversations implements ConversationRepository {

        @Override
        public Optional<Conversation> findById(String id) {
            return Optional.ofNullable(stored.get(id));
        }

        @Override
        public Optional<Conversation> findByDirectKey(String directKey) {
            return stored.values().stream()
                    .filter(c -> directKey.equals(c.directKey()))
                    .findFirst();
        }

        @Override
        public Conversation insert(Conversation conversation) {
            stored.put(conversation.id(), conversation);
            return conversation;
        }

        @Override
        public Optional<Conversation> setSummaryEnabled(String id, String adminId, boolean enabled, Instant now) {
            if (beforeNextWrite != null) {
                beforeNextWrite.run();
                beforeNextWrite = null;
            }
            var current = stored.get(id);
            boolean guard = current != null
                    && current.type() == ConversationType.GROUP
                    && current.member(adminId)
                            .filter(m -> m.role() == MemberRole.ADMIN)
                            .isPresent();
            if (!guard) {
                return Optional.empty();
            }
            writes.add(id + "=" + enabled);
            var updated = copy(current, current.members(), enabled, now);
            stored.put(id, updated);
            return Optional.of(updated);
        }

        @Override
        public Optional<Conversation> changeMembers(
                String id, long expectedVersion, Set<String> remove, List<Member> add, Instant now) {
            var members = new ArrayList<Member>(add);
            return write(id, expectedVersion, c -> {
                c.members().stream().filter(m -> !remove.contains(m.userId())).forEach(members::add);
                return withMembers(c, members, now);
            });
        }

        @Override
        public Optional<Conversation> makeAdmin(String id, long expectedVersion, String userId, Instant now) {
            return write(id, expectedVersion, c -> withRole(c, userId, MemberRole.ADMIN));
        }

        private Optional<Conversation> write(
                String id, long expectedVersion, java.util.function.UnaryOperator<Conversation> change) {
            if (beforeNextWrite != null) {
                var other = beforeNextWrite;
                beforeNextWrite = null;
                other.run();
            }
            if (stored.get(id).membersVersion() != expectedVersion) {
                return Optional.empty();
            }
            return Optional.of(stored.computeIfPresent(id, (k, c) -> change.apply(c)));
        }

        @Override
        public boolean advanceCursors(String id, String userId, long upToSeq, boolean read) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Conversation> findForMember(String userId, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<MemberCursors> findCursors(String id, String userId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<SyncView> findSyncViews(String userId, int limit) {
            throw new UnsupportedOperationException();
        }
    }

    /** Every user is known; no names. */
    static final class NoUsers implements UserDirectory {

        @Override
        public void record(Jwt token) {}

        @Override
        public Set<String> unknown(Collection<String> ids) {
            return Set.of();
        }

        @Override
        public Map<String, String> namesOf(Collection<String> ids) {
            return Map.of();
        }
    }
}
