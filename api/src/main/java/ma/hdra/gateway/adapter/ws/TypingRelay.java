package ma.hdra.gateway.adapter.ws;

import ma.hdra.messaging.ConversationMembers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Story 2.3: throttle → members → node channels. Runs on its own virtual thread so the Mongo read and Redis round
 * trips never hold up the typist's socket (review 2.2). A non-member's typing is dropped without a word.
 */
@Component
class TypingRelay {

    private static final Logger log = LoggerFactory.getLogger(TypingRelay.class);

    private final TypingThrottle throttle;
    private final ConversationMembers members;
    private final RedisLiveDelivery delivery;

    TypingRelay(TypingThrottle throttle, ConversationMembers members, RedisLiveDelivery delivery) {
        this.throttle = throttle;
        this.members = members;
        this.delivery = delivery;
    }

    void typing(String userId, String conversationId) {
        if (throttle.tryAcquire(userId, conversationId)) {
            Thread.ofVirtual().name("typing-relay").start(() -> relay(userId, conversationId));
        }
    }

    private void relay(String userId, String conversationId) {
        try {
            var memberIds = members.membersOf(conversationId);
            if (memberIds.contains(userId)) {
                delivery.deliverTyping(
                        conversationId,
                        userId,
                        memberIds.stream().filter(id -> !id.equals(userId)).toList());
            }
        } catch (RuntimeException e) {
            log.warn("typing push failed: {}", e.getClass().getSimpleName());
        }
    }
}
