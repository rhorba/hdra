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
}
