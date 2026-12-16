package ma.hdra.media.application;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Story 4.1 / ADR-8: the object store behind media, spoken to over the S3 API (SeaweedFS locally, AWS S3 in prod).
 * Clients upload and download straight to and from it with presigned URLs; bytes never pass through the API.
 */
public interface MediaStore {

    /** A presigned URL and when it stops working. The URL is a bearer credential, so it is never printed. */
    record Presigned(URI url, Instant expiresAt) {

        @Override
        public String toString() {
            return "Presigned[expiresAt=" + expiresAt + "]";
        }
    }

    /** What the store holds under a key. */
    record StoredObject(long size, String contentType) {}

    /**
     * A PUT URL for {@code key} valid for {@code ttl}, signed with {@code Content-Type: mime} and
     * {@code Content-Length: size}, so the store rejects an upload of any other type or length.
     */
    Presigned presignPut(String key, String mime, long size, Duration ttl);

    /** The object's size and type, or empty when nothing is stored under {@code key}. */
    Optional<StoredObject> head(String key);

    /** A GET URL for {@code key} valid for {@code ttl}. */
    Presigned presignGet(String key, Duration ttl);

    /**
     * Story 4.1, the thumbnail job: the object's bytes, or empty when nothing is stored under {@code key}. Never reads
     * more than {@code maxBytes + 1} bytes, so a stored object can never exhaust the heap.
     *
     * @throws TooLargeException when the object is larger than {@code maxBytes}
     * @throws RuntimeException when the store cannot be reached or fails (transient: the caller may retry)
     */
    Optional<byte[]> get(String key, long maxBytes);

    /** Story 4.1, the thumbnail job: stores {@code bytes} under {@code key}, replacing any object there. */
    void put(String key, byte[] bytes, String contentType);

    /** Story 4.4: removes the object under {@code key}; nothing stored there is not an error (S3 DELETE semantics). */
    void delete(String key);

    /** The object is larger than the caller allowed. Permanent for that object. */
    final class TooLargeException extends RuntimeException {

        public TooLargeException() {
            super("Media object is larger than allowed", null, false, false);
        }
    }
}
