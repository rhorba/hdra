package ma.hdra.messaging.domain;

import ma.hdra.messaging.MessageStored;

/**
 * Story 4.1: the image an IMAGE message points at (system design §collections). {@code key} is the store key
 * {@code media/{conversationId}/{mediaId}}; {@code mime} and {@code size} come from the store's HEAD, never from the
 * client; {@code w}/{@code h} are the client's claim until the thumbnail job measures them. {@code thumbKey} stays null
 * until a thumbnail exists.
 */
public record MessageMedia(String key, String mime, long size, int w, int h, String thumbKey, Status status) {

    /** Matches the {@code messages} validator enum (M008). */
    public enum Status {
        PENDING,
        READY,
        FAILED
    }

    /** The id clients know the image by: the key's last segment. The key itself never leaves the server. */
    public String mediaId() {
        return key.substring(key.lastIndexOf('/') + 1);
    }

    /**
     * The shape events, history and sync carry. It names the image by {@link #mediaId()}, never by {@code key}: the
     * store key never leaves the server.
     */
    public MessageStored.Media toWire() {
        return new MessageStored.Media(mediaId(), mime, size, w, h);
    }
}
