package ma.hdra.gateway.adapter.ws;

import java.util.List;
import java.util.regex.Pattern;
import ma.hdra.messaging.ConversationMembers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Story 2.3: shape check → throttle → members → node channels. A typing frame is never answered, so anything that is not
 * a member's typing in a real conversation is dropped without a word.
 *
 * <p>Review 2.3: only ObjectId-shaped ids reach the throttle, so its keys stay small; the membership read runs on the
 * socket's own thread, so one socket has at most one Mongo read in flight however fast it sends (as receipts do). Only
 * the Redis push moves to a virtual thread, and only for a member, at most once per conversation every 3 s.
 */
@Component
class TypingRelay {

    private static final Logger log = LoggerFactory.getLogger(TypingRelay.class);
    private static final Pattern OBJECT_ID = Pattern.compile("[0-9a-fA-F]{24}");

    private final TypingThrottle throttle;
    private final ConversationMembers members;
    private final RedisLiveDelivery delivery;

    TypingRelay(TypingThrottle throttle, ConversationMembers members, RedisLiveDelivery delivery) {
        this.throttle = throttle;
        this.members = members;
        this.delivery = delivery;
    }

    void typing(String userId, String conversationId) {
        if (!OBJECT_ID.matcher(conversationId).matches() || !throttle.tryAcquire(userId, conversationId)) {
            return;
        }
        List<String> memberIds;
        try {
            memberIds = members.membersOf(conversationId);
        } catch (RuntimeException e) {
            log.warn("typing dropped: {}", e.getClass().getSimpleName());
            return;
        }
        if (!memberIds.contains(userId)) {
            return;
        }
        var others = memberIds.stream().filter(id -> !id.equals(userId)).toList();
        Thread.ofVirtual().name("typing-push").start(() -> {
            try {
                delivery.deliverTyping(conversationId, userId, others);
            } catch (RuntimeException e) {
                log.warn("typing push failed: {}", e.getClass().getSimpleName());
            }
        });
    }
}
