package ma.hdra.messaging.application;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import ma.hdra.messaging.application.ConversationRepository.MemberCursors;
import ma.hdra.messaging.application.MessageHistoryService.Entry;
import org.bson.types.ObjectId;
import org.springframework.stereotype.Service;

/**
 * Story 3.1, system design §sync: the source of truth after a reconnect or a seq gap. For each of the caller's
 * conversations with messages after the client's cursor, or that the client asked about, it returns those messages
 * (oldest first) and the read state, so ticks and unread counts catch up too.
 *
 * <p>Membership comes from the caller's own conversation list, never from the request: a cursor for a conversation the
 * caller is not in, or one that does not exist or is malformed, is ignored, so the answer is the same as without it
 * (security doc §1). A cursor below the caller's join point is raised to it (database doc §3.6).
 *
 * <p>Story 6.3: {@code sync.gap.repairs} counts the conversations whose cursor was behind and got messages. A reconnect
 * catch-up and a seq gap ask the same question here, so it counts both, and each further page of a long catch-up too.
 */
@Service
public class SyncService {

    /** Messages per conversation in one response. */
    public static final int MAX_PER_CONVERSATION = 200;

    /** Messages in one response, across conversations. */
    public static final int MAX_PER_RESPONSE = 1_000;

    /** Conversations considered per call (most recently updated first) and cursors accepted. */
    public static final int MAX_CONVERSATIONS = 1_000;

    /**
     * Conversations returned only for their read state (asked about, nothing new), most recently updated first. Bounds
     * the response for a member of many large groups (3.1 review); older quiet ones refresh when they see activity.
     */
    public static final int MAX_READ_STATE_ONLY = 100;

    /** {@code hasMore}: this conversation has messages after the last one returned. */
    public record ConversationSync(
            String conversationId, long lastSeq, List<Entry> messages, boolean hasMore, ReadState readState) {}

    /** The caller's own read cursor (for unread counts across devices) and the other members' cursors (ticks). */
    public record ReadState(Long myLastReadSeq, List<MemberCursor> members) {}

    public record MemberCursor(String userId, Long lastDeliveredSeq, Long lastReadSeq) {}

    /** {@code hasMore}: call again with the new cursors; something was left out. */
    public record Result(List<ConversationSync> conversations, boolean hasMore) {}

    private final ConversationRepository conversations;
    private final MessageRepository messages;
    private final BodyCipher cipher;
    private final Counter repairs;

    SyncService(
            ConversationRepository conversations, MessageRepository messages, BodyCipher cipher, MeterRegistry meters) {
        this.conversations = conversations;
        this.messages = messages;
        this.cipher = cipher;
        this.repairs = Counter.builder("sync.gap.repairs")
                .description("Conversations a sync returned messages for behind the client's cursor;"
                        + " a reconnect catch-up and a seq gap look the same")
                .register(meters);
    }

    /** @param cursors conversation id → the highest seq the client holds; checked by the web adapter (≥ 0) */
    public Result sync(String me, Map<String, Long> cursors) {
        var known = canonical(cursors);
        var result = new ArrayList<ConversationSync>();
        boolean hasMore = false;
        int budget = MAX_PER_RESPONSE;
        int readStateOnly = 0;
        int repaired = 0;
        for (var view : conversations.findSyncViews(me, MAX_CONVERSATIONS)) {
            var mine = view.members().stream()
                    .filter(m -> m.userId().equals(me))
                    .findFirst()
                    .orElse(null);
            if (mine == null) {
                continue; // removed between the query and now: nothing to say
            }
            Long cursor = known.get(view.id());
            long after = Math.max(cursor == null ? 0 : cursor, mine.joinedSeq());
            boolean behind = view.lastSeq() > after;
            if (!behind && cursor == null) {
                continue; // nothing new, and the client did not ask about it
            }
            if (!behind && readStateOnly++ >= MAX_READ_STATE_ONLY) {
                continue; // no hasMore: asking again would return the same quiet conversations first
            }
            List<Entry> sent = List.of();
            boolean more = false;
            if (behind) {
                int take = Math.min(MAX_PER_CONVERSATION, budget);
                if (take == 0) {
                    hasMore = true;
                    continue; // no budget left for its messages: the next call brings it, read state included
                }
                // One extra tells whether more exist; seq may have gaps, so lastSeq cannot.
                var found = messages.findAfter(view.id(), after, take + 1);
                more = found.size() > take;
                sent = found.stream()
                        .limit(take)
                        .map(m -> MessageHistoryService.read(cipher, m))
                        .toList();
                budget -= sent.size();
                hasMore |= more;
            }
            if (cursor != null && !sent.isEmpty()) {
                repaired++;
            }
            result.add(
                    new ConversationSync(view.id(), view.lastSeq(), sent, more, readState(me, mine, view.members())));
        }
        repairs.increment(repaired);
        return new Result(result, hasMore);
    }

    private static ReadState readState(String me, MemberCursors mine, List<MemberCursors> members) {
        var others = members.stream()
                .filter(m -> !m.userId().equals(me))
                .map(m -> new MemberCursor(m.userId(), m.lastDeliveredSeq(), m.lastReadSeq()))
                .toList();
        return new ReadState(mine.lastReadSeq(), others);
    }

    /** Ids as stored (lower-case hex); malformed ones dropped; the highest cursor wins if one id appears twice. */
    private static Map<String, Long> canonical(Map<String, Long> cursors) {
        var known = new HashMap<String, Long>();
        if (cursors == null) {
            return known;
        }
        cursors.forEach((id, seq) -> {
            if (id != null && seq != null && ObjectId.isValid(id)) {
                known.merge(new ObjectId(id).toHexString(), Math.max(seq, 0), Math::max);
            }
        });
        return known;
    }
}
