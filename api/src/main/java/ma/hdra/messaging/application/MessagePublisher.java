package ma.hdra.messaging.application;

import ma.hdra.messaging.MessageStored;

/** Port to the event log (Kafka adapter). Fire-and-forget: a lost publish costs only the live push (ADR-4). */
public interface MessagePublisher {

    void publish(MessageStored event);
}
