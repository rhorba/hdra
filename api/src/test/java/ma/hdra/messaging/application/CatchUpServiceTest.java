package ma.hdra.messaging.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import ma.hdra.messaging.CatchUp;
import ma.hdra.messaging.CatchUp.Line;
import ma.hdra.messaging.CatchUp.Refused;
import ma.hdra.messaging.application.ConversationRepository.MemberCursors;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import ma.hdra.messaging.domain.Message;
import ma.hdra.messaging.domain.MessageMedia;
import ma.hdra.messaging.domain.MessageType;
import org.junit.jupiter.api.Test;

/** Story 5.2: the unread window the catch-up summary reads, and the rules that refuse it. */
class CatchUpServiceTest {

    static final String ID = "65a1b2c3d4e5f6a7b8c9d0e1";

    final ConversationRepository conversations = mock(ConversationRepository.class);
    final MessageRepository messages = mock(MessageRepository.class);
    final CatchUp catchUp = new CatchUpService(conversations, messages, new FakeCipher());

    @Test
    void readsTheTextMessagesAfterTheReadCursorOldestFirst() {
        group(true, 6);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 0, 6L, 3L)));
        when(messages.findPage(ID, 3, 7, CatchUp.MAX_MESSAGES))
                .thenReturn(List.of(text(6, "youssef"), text(5, "salma"), text(4, "youssef")));

        var window = catchUp.unread("amina", ID, null);

        assertThat(window.lines())
                .containsExactly(
                        new Line(4, "youssef", "body 4"),
                        new Line(5, "salma", "body 5"),
                        new Line(6, "youssef", "body 6"));
    }

    @Test
    void aMemberWhoJoinedLateStartsAfterTheJoinPointNotAnOlderReadCursor() {
        group(true, 9);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 5, null, null)));
        when(messages.findPage(ID, 5, 10, CatchUp.MAX_MESSAGES)).thenReturn(List.of(text(6, "youssef")));

        assertThat(catchUp.unread("amina", ID, null).lines())
                .extracting(Line::seq)
                .containsExactly(6L);
    }

    @Test
    void anAfterSeqBelowTheReadCursorReadsFromThere() {
        group(true, 6);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 0, 6L, 6L)));
        when(messages.findPage(ID, 3, 7, CatchUp.MAX_MESSAGES))
                .thenReturn(List.of(text(6, "youssef"), text(5, "salma"), text(4, "youssef")));

        assertThat(catchUp.unread("amina", ID, 3L).lines())
                .extracting(Line::seq)
                .containsExactly(4L, 5L, 6L);
    }

    @Test
    void anAfterSeqBelowTheJoinPointIsClampedToIt() {
        group(true, 9);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 5, 9L, 9L)));
        when(messages.findPage(ID, 5, 10, CatchUp.MAX_MESSAGES)).thenReturn(List.of(text(6, "youssef")));

        assertThat(catchUp.unread("amina", ID, 0L).lines())
                .extracting(Line::seq)
                .containsExactly(6L);
        verify(messages, never()).findPage(ID, 0, 10, CatchUp.MAX_MESSAGES);
    }

    @Test
    void imagesSystemMessagesDeletedMessagesAndUnreadableBodiesAreLeftOut() {
        group(true, 6);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 0, null, null)));
        var image = new Message(
                ID,
                2,
                "salma",
                "phone",
                "m-2",
                MessageType.IMAGE,
                new byte[] {2},
                1,
                Instant.EPOCH,
                new MessageMedia("media/" + ID + "/x", "image/png", 3, 1, 1, null, MessageMedia.Status.READY));
        var system = new Message(ID, 3, "amina", "srv", "m-3", MessageType.SYSTEM, new byte[] {3}, 1, Instant.EPOCH);
        var deleted = new Message(
                ID,
                4,
                "salma",
                "phone",
                "m-4",
                MessageType.TEXT,
                new byte[0],
                1,
                Instant.EPOCH,
                null,
                null,
                Instant.EPOCH);
        var unreadable =
                new Message(ID, 5, "salma", "phone", "m-5", MessageType.TEXT, new byte[] {5}, 0, Instant.EPOCH);
        when(messages.findPage(ID, 0, 7, CatchUp.MAX_MESSAGES))
                .thenReturn(List.of(text(6, "youssef"), unreadable, deleted, system, image, text(1, "salma")));

        assertThat(catchUp.unread("amina", ID, null).lines())
                .extracting(Line::seq)
                .containsExactly(1L, 6L);
    }

    @Test
    void nothingUnreadReadsNoMessage() {
        group(true, 6);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.of(new MemberCursors("amina", 0, 6L, 6L)));

        assertThat(catchUp.unread("amina", ID, null).lines()).isEmpty();
        verify(messages, never()).findPage(anyString(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void aNonMemberAnUnknownIdAndAMalformedIdAreAllNotFound() {
        group(true, 6);

        for (var attempt : List.of(
                new String[] {"stranger", ID},
                new String[] {"amina", "65a1b2c3d4e5f6a7b8c9d0e2"},
                new String[] {"amina", "not-an-id"},
                new String[] {"amina", null})) {
            assertThatThrownBy(() -> catchUp.ensureSummarisable(attempt[0], attempt[1]))
                    .isInstanceOfSatisfying(Refused.class, e -> {
                        assertThat(e.kind()).isEqualTo(Refused.Kind.NOT_FOUND);
                        assertThat(e).hasMessage("Conversation not found.");
                    });
            assertThatThrownBy(() -> catchUp.unread(attempt[0], attempt[1], null))
                    .isInstanceOf(Refused.class);
        }
        verify(messages, never()).findPage(anyString(), anyLong(), anyLong(), anyInt());
    }

    @Test
    void aGroupThatHasNotOptedInIsAConflict() {
        group(false, 6);

        assertThatThrownBy(() -> catchUp.ensureSummarisable("amina", ID))
                .isInstanceOfSatisfying(Refused.class, e -> assertThat(e.kind()).isEqualTo(Refused.Kind.CONFLICT))
                .hasMessage("Summaries are off for this group.");
        assertThatThrownBy(() -> catchUp.unread("amina", ID, null)).hasMessage("Summaries are off for this group.");
    }

    @Test
    void aDirectConversationIsAConflict() {
        when(conversations.findById(ID))
                .thenReturn(Optional.of(conversation(ConversationType.DIRECT, true, 6, List.of(member("amina")))));

        assertThatThrownBy(() -> catchUp.ensureSummarisable("amina", ID))
                .isInstanceOfSatisfying(Refused.class, e -> assertThat(e.kind()).isEqualTo(Refused.Kind.CONFLICT))
                .hasMessage("A direct conversation has no summary.");
    }

    @Test
    void aMemberRemovedBetweenTheChecksIsNotFound() {
        group(true, 6);
        when(conversations.findCursors(ID, "amina")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> catchUp.unread("amina", ID, null)).hasMessage("Conversation not found.");
    }

    @Test
    void aLinePrintsItsLengthNeverItsText() {
        assertThat(new Line(4, "amina", "secret words").toString())
                .doesNotContain("secret")
                .contains("12 chars");
    }

    private void group(boolean summaryEnabled, long lastSeq) {
        when(conversations.findById(ID))
                .thenReturn(Optional.of(conversation(
                        ConversationType.GROUP,
                        summaryEnabled,
                        lastSeq,
                        List.of(member("amina"), member("youssef"), member("salma")))));
    }

    private static Conversation conversation(
            ConversationType type, boolean summaryEnabled, long lastSeq, List<Member> members) {
        return new Conversation(
                ID, type, "Family", members, null, lastSeq, 1, summaryEnabled, Instant.EPOCH, Instant.EPOCH);
    }

    private static Member member(String userId) {
        return Member.founding(userId, MemberRole.MEMBER, Instant.EPOCH);
    }

    private static Message text(long seq, String senderId) {
        return new Message(
                ID, seq, senderId, "phone", "m-" + seq, MessageType.TEXT, new byte[] {(byte) seq}, 1, Instant.EPOCH);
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
