package ma.hdra.gateway.adapter.ws;

import java.util.List;
import ma.hdra.messaging.MessageStored;

/** What one node receives on {@code hdra:node:{id}}: the devices it holds, and the event with its ciphertext. */
record NodePayload(List<Target> targets, MessageStored event) {

    record Target(String userId, String deviceId) {}
}
