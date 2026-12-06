package ma.hdra.gateway;

import java.util.Collection;
import ma.hdra.messaging.MessageStored;

/**
 * Story 2.1, the gateway's public API: push a stored message to every online device of these users, wherever their
 * sockets live (ADR-4). The device that sent it is skipped: it already has the ack. Offline devices get it from sync.
 */
public interface LiveDelivery {

    void deliver(MessageStored event, Collection<String> userIds);
}
