package ma.hdra.media.application;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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

    /** Story 5.3: one key the store holds, and when it was last written. */
    record Listed(String key, Instant lastModified) {}

    /** Story 5.3: one page of a listing; {@code next} is null on the last page. */
    record Page(List<Listed> objects, String next) {}

    /**
     * Story 5.3, the orphan media sweep: up to {@code limit} keys under {@code prefix} in key order, starting where
     * {@code token} (a previous page's {@code next}, or null for the first page) left off.
     */
    Page list(String prefix, String token, int limit);

    /**
     * Story 5.3: removes every key in {@code keys} (at most 1000) in one request; keys not stored are not an error.
     *
     * @throws RuntimeException when the request fails or the store reports a key it could not delete
     */
    void deleteAll(List<String> keys);

    /** The object is larger than the caller allowed. Permanent for that object. */
    final class TooLargeException extends RuntimeException {

        public TooLargeException() {
            super("Media object is larger than allowed", null, false, false);
        }
    }
}
