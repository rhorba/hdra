package ma.hdra.messaging;

import java.util.Set;

/**
 * Story 7.1, the module's public in-process event: a group was created, or its members or their roles changed, and the
 * change is stored. {@code userIds} are the members before and after it, so someone just removed hears of it too. No
 * Kafka topic: a client that misses the push re-reads its list on the next connect.
 */
public record ConversationChanged(String conversationId, Set<String> userIds) {}
