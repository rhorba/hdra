package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.LongStream;
import ma.hdra.messaging.MessageSender.Result.Ack;
import ma.hdra.messaging.application.ConversationRepository.MemberCursors;
import ma.hdra.messaging.application.ConversationRepository.SyncView;
import ma.hdra.messaging.application.MessageHistoryService.Entry;
import ma.hdra.messaging.application.SyncService.ConversationSync;
import ma.hdra.messaging.application.SyncService.MemberCursor;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageType;
import org.bson.types.ObjectId;
import org.junit.jupiter.api.Test;

/** Story 3.1: what a sync returns, against in-memory stores. */
class SyncServiceTest {

    static final String ME = "amina";

    final List<SyncView> views = new ArrayList<>();
    final Map<String, List<Long>> stored = new HashMap<>();
    final Set<Long> unreadable = new java.util.HashSet<>();
    /** Story 4.4: seqs stored as something other than a plain TEXT message. */
    final Map<Long, Message> special = new HashMap<>();

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    final SyncService sync = new SyncService(new FakeConversations(), new FakeMessages(), new FakeCipher(), meters);

    @Test
    void returnsTheMessagesAfterTheCursorOldestFirstWithTheReadState() {
        var id = conversation(5, cursors(ME, 0, 2L, 1L), cursors("youssef", 0, 5L, 3L));

        var result = sync.sync(ME, Map.of(id, 2L));

        assertThat(result.hasMore()).isFalse();
        var c = only(result.conversations());
        assertThat(c.conversationId()).isEqualTo(id);
        assertThat(c.lastSeq()).isEqualTo(5);
        assertThat(seqs(c)).containsExactly(3L, 4L, 5L);
        assertThat(c.messages().getFirst().body()).isEqualTo("body 3");
        assertThat(c.hasMore()).isFalse();
        assertThat(c.readState().myLastReadSeq()).isEqualTo(1L);
        assertThat(c.readState().members()).containsExactly(new MemberCursor("youssef", 5L, 3L));
    }

    @Test
    void withoutACursorAConversationStartsAtTheJoinAndACursorBelowTheJoinIsRaised() {
        var joinedLate = conversation(10, cursors(ME, 6, null, null), cursors("youssef", 0, null, null));
        var alsoLate = conversation(10, cursors(ME, 8, null, null), cursors("youssef", 0, null, null));

        var result = sync.sync(ME, Map.of(alsoLate, 1L));

        assertThat(seqs(find(result.conversations(), joinedLate))).containsExactly(7L, 8L, 9L, 10L);
        assertThat(seqs(find(result.conversations(), alsoLate))).containsExactly(9L, 10L);
    }

    @Test
    void aQuietConversationIsLeftOutUnlessTheClientAskedAboutIt() {
        var quiet = conversation(4, cursors(ME, 0, null, null), cursors("youssef", 0, 4L, 4L));
        var nothingVisible = conversation(3, cursors(ME, 3, null, null), cursors("youssef", 0, null, null));

        assertThat(sync.sync(ME, Map.of(quiet, 4L)).conversations())
                .singleElement()
                .satisfies(c -> {
                    assertThat(c.messages()).isEmpty();
                    assertThat(c.readState().members()).containsExactly(new MemberCursor("youssef", 4L, 4L));
                });
        // Without cursors: quiet counts from the join (it has 4 unseen); nothingVisible has nothing after the join.
        assertThat(sync.sync(ME, Map.of()).conversations())
                .extracting(ConversationSync::conversationId)
                .containsExactly(quiet)
                .doesNotContain(nothingVisible);
    }

    @Test
    void cursorsForOtherOrMalformedIdsChangeNothingAndCaseOrDuplicatesDoNotMatter() {
        var id = conversation(3, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        var baseline = sync.sync(ME, Map.of(id, 1L));

        var cursors = new HashMap<String, Long>();
        cursors.put(id.toUpperCase(), 0L);
        cursors.put(id, 1L); // the same conversation twice: the highest cursor wins
        cursors.put(new ObjectId().toHexString(), 0L);
        cursors.put("not-an-id", 0L);
        cursors.put(null, 0L);

        assertThat(sync.sync(ME, cursors)).isEqualTo(baseline);
    }

    @Test
    void aConversationWithMoreThanTwoHundredNewMessagesSaysSo() {
        var id = conversation(250, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));

        var first = sync.sync(ME, Map.of());
        var page = only(first.conversations());
        assertThat(page.messages()).hasSize(SyncService.MAX_PER_CONVERSATION);
        assertThat(page.hasMore()).isTrue();
        assertThat(first.hasMore()).isTrue();

        var second = only(sync.sync(ME, Map.of(id, 200L)).conversations());
        assertThat(seqs(second)).first().isEqualTo(201L);
        assertThat(second.messages()).hasSize(50);
        assertThat(second.hasMore()).isFalse();
    }

    @Test
    void readStateAloneComesForTheHundredMostRecentlyActiveQuietConversations() {
        var cursors = new HashMap<String, Long>();
        var behind = conversation(3, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        cursors.put(behind, 1L);
        var quiet = new ArrayList<String>();
        for (int i = 0; i < SyncService.MAX_READ_STATE_ONLY + 5; i++) {
            var id = conversation(2, cursors(ME, 0, null, null), cursors("youssef", 0, 2L, 2L));
            quiet.add(id);
            cursors.put(id, 2L);
        }

        var result = sync.sync(ME, cursors);

        var listed = result.conversations().stream()
                .map(ConversationSync::conversationId)
                .toList();
        assertThat(listed).hasSize(SyncService.MAX_READ_STATE_ONLY + 1).contains(behind);
        assertThat(listed).containsAll(quiet.subList(0, SyncService.MAX_READ_STATE_ONLY));
        assertThat(listed).doesNotContainAnyElementsOf(quiet.subList(SyncService.MAX_READ_STATE_ONLY, quiet.size()));
        assertThat(result.hasMore()).as("asking again would not bring the rest").isFalse();
    }

    @Test
    void exactlyTwoHundredNewMessagesIsNotMore() {
        conversation(200, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));

        var result = sync.sync(ME, Map.of());

        assertThat(only(result.conversations()).messages()).hasSize(200);
        assertThat(only(result.conversations()).hasMore()).isFalse();
        assertThat(result.hasMore()).isFalse();
    }

    @Test
    void theResponseBudgetCutsAcrossConversationsAndTheRestComesNextCall() {
        var ids = new ArrayList<String>();
        for (int i = 0; i < 5; i++) {
            ids.add(conversation(199, cursors(ME, 0, null, null), cursors("youssef", 0, null, null)));
        }
        var partly = conversation(10, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        var left = conversation(10, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));

        var result = sync.sync(ME, Map.of(left, 0L));

        assertThat(result.hasMore()).isTrue();
        assertThat(result.conversations().stream()
                        .mapToInt(c -> c.messages().size())
                        .sum())
                .isEqualTo(SyncService.MAX_PER_RESPONSE);
        var cut = find(result.conversations(), partly);
        assertThat(seqs(cut)).containsExactly(1L, 2L, 3L, 4L, 5L);
        assertThat(cut.hasMore()).isTrue();
        assertThat(result.conversations())
                .as("no budget left for it, not even its read state")
                .noneMatch(c -> c.conversationId().equals(left));
        assertThat(ids).hasSize(5);
    }

    @Test
    void aGapInSeqIsNotMistakenForMore() {
        var id = conversation(5, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        stored.get(id).remove(4L); // seq 5 assigned, never stored (database doc §3.5)
        stored.get(id).remove(3L);

        var c = only(sync.sync(ME, Map.of()).conversations());

        assertThat(seqs(c)).containsExactly(1L, 2L, 5L);
        assertThat(c.hasMore()).isFalse();
    }

    @Test
    void anUnreadableBodyIsFlaggedAndTheRestStillComes() {
        conversation(3, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        unreadable.add(2L);

        var c = only(sync.sync(ME, Map.of()).conversations());

        assertThat(c.messages()).extracting(Entry::unreadable).containsExactly(false, true, false);
        assertThat(c.messages().get(1).body()).isNull();
    }

    /** Story 4.4: a device offline during a delete learns of it here, from its old cursor. */
    @Test
    void aTombstoneAndItsDeleteEventComeBackMarkedAsSuchNotUnreadable() {
        var id = conversation(5, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        special.put(
                2L,
                new Message(
                        id,
                        2,
                        "youssef",
                        "phone",
                        "m-2",
                        MessageType.IMAGE,
                        new byte[0],
                        0,
                        Instant.EPOCH,
                        null,
                        null,
                        Instant.EPOCH.plusSeconds(30)));
        special.put(
                5L,
                new Message(
                        id,
                        5,
                        "youssef",
                        null,
                        "delete:2",
                        MessageType.DELETE,
                        new byte[0],
                        0,
                        Instant.EPOCH.plusSeconds(30),
                        null,
                        2L,
                        null));

        var c = only(sync.sync(ME, Map.of(id, 1L)).conversations());

        assertThat(seqs(c)).as("the event counts as a message").containsExactly(2L, 3L, 4L, 5L);
        assertThat(c.messages()).extracting(Entry::unreadable).containsOnly(false);
        var tombstone = c.messages().getFirst();
        assertThat(tombstone.type()).isEqualTo(MessageType.IMAGE);
        assertThat(tombstone.deleted()).isTrue();
        assertThat(tombstone.body()).isNull();
        assertThat(tombstone.media()).isNull();
        var event = c.messages().getLast();
        assertThat(event.type()).isEqualTo(MessageType.DELETE);
        assertThat(event.targetSeq()).isEqualTo(2L);
        assertThat(event.body()).isNull();
        assertThat(event.deleted()).isFalse();
        assertThat(c.hasMore()).isFalse();
    }

    @Test
    void aConversationTheCallerLeftMeanwhileIsSkipped() {
        // The store matched the caller, but the members list read back no longer has them.
        conversation(3, cursors("youssef", 0, null, null), cursors("salma", 0, null, null));

        assertThat(sync.sync(ME, Map.of()).conversations()).isEmpty();
    }

    // ---- story 6.3: sync.gap.repairs ----

    @Test
    void eachConversationWithMessagesBehindTheClientsCursorIsOneRepair() {
        var one = conversation(5, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        var two = conversation(9, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        assertThat(repairs()).isZero();

        sync.sync(ME, Map.of(one, 2L, two, 0L));

        assertThat(repairs()).as("per conversation, not per message").isEqualTo(2);
        assertThat(meters.get("sync.gap.repairs").counter().getId().getTags()).isEmpty();
    }

    @Test
    void withoutACursorOrWithoutMessagesNothingWasRepaired() {
        var quiet = conversation(4, cursors(ME, 0, null, null), cursors("youssef", 0, 4L, 4L));
        var neverStored = conversation(5, cursors(ME, 0, null, null), cursors("youssef", 0, null, null));
        stored.get(neverStored).remove(5L); // seq assigned, never stored: nothing comes back
        conversation(3, cursors(ME, 0, null, null), cursors("youssef", 0, null, null)); // no cursor sent
        var cursors = new HashMap<String, Long>();
        cursors.put(quiet, 4L);
        cursors.put(neverStored, 4L);
        cursors.put("not-an-id", 0L);
        cursors.put(new ObjectId().toHexString(), 0L);

        assertThat(sync.sync(ME, cursors).conversations()).hasSize(3);

        assertThat(repairs()).isZero();
    }

    private double repairs() {
        return meters.get("sync.gap.repairs").counter().count();
    }

    // ---- fixtures ----

    private String conversation(long lastSeq, MemberCursors... members) {
        var id = new ObjectId().toHexString();
        views.add(new SyncView(id, lastSeq, List.of(members)));
        stored.put(
                id, new ArrayList<>(LongStream.rangeClosed(1, lastSeq).boxed().toList()));
        return id;
    }

    private static MemberCursors cursors(String userId, long joinedSeq, Long delivered, Long read) {
        return new MemberCursors(userId, joinedSeq, delivered, read);
    }

    private static List<Long> seqs(ConversationSync c) {
        return c.messages().stream().map(Entry::seq).toList();
    }

    private static ConversationSync only(List<ConversationSync> conversations) {
        assertThat(conversations).hasSize(1);
        return conversations.getFirst();
    }

    private static ConversationSync find(List<ConversationSync> conversations, String id) {
        return conversations.stream()
                .filter(c -> c.conversationId().equals(id))
                .findFirst()
                .orElseThrow();
    }

    final class FakeConversations implements ConversationRepository {

        @Override
        public List<SyncView> findSyncViews(String userId, int limit) {
            return views.stream().limit(limit).toList();
        }

        @Override
        public Optional<Conversation> findById(String id) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Conversation> findByDirectKey(String directKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Conversation> changeMembers(
                String id, long expectedVersion, Set<String> remove, List<Member> add, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Conversation> makeAdmin(String id, long expectedVersion, String userId, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Conversation insert(Conversation conversation) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Conversation> setSummaryEnabled(String id, String adminId, boolean enabled, Instant now) {
            throw new UnsupportedOperationException();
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
    }

    final class FakeMessages implements MessageRepository {

        @Override
        public List<Message> findAfter(String conversationId, long afterSeq, int limit) {
            return stored.get(conversationId).stream()
                    .filter(seq -> seq > afterSeq)
                    .limit(limit)
                    .map(seq -> special.containsKey(seq)
                            ? special.get(seq)
                            : new Message(
                                    conversationId,
                                    seq,
                                    "youssef",
                                    "phone",
                                    "m-" + seq,
                                    MessageType.TEXT,
                                    new byte[] {seq.byteValue()},
                                    unreadable.contains(seq) ? 0 : 1,
                                    Instant.EPOCH))
                    .toList();
        }

        @Override
        public Optional<Ack> findAck(String conversationId, String senderId, String clientMsgId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public java.util.OptionalLong nextSeq(String conversationId, String senderId, Instant now) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Ack insert(Message message) {
            throw new UnsupportedOperationException();
        }

        @Override
        public List<Message> findPage(String conversationId, long afterSeq, long beforeSeq, int limit) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean completeMedia(String conversationId, long seq, int w, int h, String thumbKey) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean failMedia(String conversationId, long seq) {
            throw new UnsupportedOperationException();
        }

        @Override
        public Optional<Message> find(String conversationId, long seq) {
            throw new UnsupportedOperationException();
        }

        @Override
        public DeleteResult deleteForEveryone(String conversationId, long targetSeq, String senderId, Instant now) {
            throw new UnsupportedOperationException();
        }
    }

    static final class FakeCipher implements BodyCipher {

        @Override
        public Sealed seal(String conversationId, String plaintext) {
            throw new UnsupportedOperationException();
        }

        @Override
        public String open(String conversationId, byte[] bodyEnc, int keyVersion) {
            if (keyVersion == 0) {
                throw new IllegalStateException("unreadable");
            }
            return "body " + bodyEnc[0];
        }
    }
}
