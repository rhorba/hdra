package ma.hdra.media.adapter.kafka;

import ma.hdra.media.application.ThumbnailService;
import ma.hdra.messaging.MessageStored;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.1: thumbnails are a second consumer group, {@code hdra-media}, on the stored-messages topic (no topic of
 * their own). Anything but an IMAGE message with media is skipped without touching the store. A transient store error
 * escapes, so this listener's own error handler ({@link ThumbnailKafkaConfig}: exponential backoff, 5 attempts) retries
 * the record and then skips it: the message stays PENDING and clients keep showing the full image. Errors never escape
 * (the service maps them to FAILED).
 */
@Component
class ThumbnailListener {

    static final String GROUP = "hdra-media";

    private final ThumbnailService thumbnails;
    private final JsonMapper json;

    ThumbnailListener(ThumbnailService thumbnails, JsonMapper json) {
        this.thumbnails = thumbnails;
        this.json = json;
    }

    @KafkaListener(
            id = "media-thumbnails",
            groupId = GROUP,
            topics = MessageStored.TOPIC,
            containerFactory = ThumbnailKafkaConfig.CONTAINER_FACTORY)
    void onMessageStored(String value) {
        var event = json.readValue(value, MessageStored.class);
        if (!"IMAGE".equals(event.messageType()) || event.media() == null) {
            return;
        }
        thumbnails.thumbnail(event.conversationId(), event.seq(), event.media().id());
    }
}
