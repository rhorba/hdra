package ma.hdra.media.adapter.s3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URL;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import ma.hdra.media.application.MediaStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import software.amazon.awssdk.core.ResponseInputStream;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.BucketAlreadyExistsException;
import software.amazon.awssdk.services.s3.model.BucketAlreadyOwnedByYouException;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.ObjectIdentifier;
import software.amazon.awssdk.services.s3.model.PutObjectRequest;
import software.amazon.awssdk.services.s3.model.S3Error;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * ADR-8: {@link MediaStore} over the S3 API. The server's own calls ({@code head}, bucket creation) go through
 * {@code s3} at {@code S3_ENDPOINT}; presigned URLs come from {@code presigner}, built for the browser-facing host. URLs
 * and credentials are never logged. Story 6.2: with a {@code cdn} signer, view URLs are CloudFront signed URLs instead;
 * uploads still go straight to the bucket.
 */
class S3MediaStore implements MediaStore {

    private static final Logger log = LoggerFactory.getLogger(S3MediaStore.class);

    /** S3's DeleteObjects limit. */
    static final int MAX_DELETE = 1000;

    private final S3Client s3;
    private final S3Presigner presigner;
    private final String bucket;
    private final CloudFrontSigner cdn;

    S3MediaStore(S3Client s3, S3Presigner presigner, String bucket) {
        this(s3, presigner, bucket, null);
    }

    /** {@code cdn} null means no CDN: view URLs are S3 presigned GETs. */
    S3MediaStore(S3Client s3, S3Presigner presigner, String bucket, CloudFrontSigner cdn) {
        this.s3 = s3;
        this.presigner = presigner;
        this.bucket = bucket;
        this.cdn = cdn;
    }

    /** Content-Type and Content-Length are signed headers: a PUT with another type or length fails the signature. */
    @Override
    public Presigned presignPut(String key, String mime, long size, Duration ttl) {
        var put = PutObjectRequest.builder()
                .bucket(bucket)
                .key(key)
                .contentType(mime)
                .contentLength(size)
                .build();
        var presigned = presigner.presignPutObject(r -> r.signatureDuration(ttl).putObjectRequest(put));
        return new Presigned(toUri(presigned.url()), presigned.expiration());
    }

    @Override
    public Optional<StoredObject> head(String key) {
        try {
            var head = s3.headObject(r -> r.bucket(bucket).key(key));
            return Optional.of(new StoredObject(head.contentLength(), head.contentType()));
        } catch (S3Exception e) {
            // HEAD has no body, so a missing key is only the status (NoSuchKeyException is a 404 S3Exception too).
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
    }

    @Override
    public Presigned presignGet(String key, Duration ttl) {
        if (cdn != null) {
            return cdn.sign(key, ttl);
        }
        var get = GetObjectRequest.builder().bucket(bucket).key(key).build();
        var presigned = presigner.presignGetObject(r -> r.signatureDuration(ttl).getObjectRequest(get));
        return new Presigned(toUri(presigned.url()), presigned.expiration());
    }

    @Override
    public Optional<byte[]> get(String key, long maxBytes) {
        ResponseInputStream<GetObjectResponse> in;
        try {
            in = s3.getObject(r -> r.bucket(bucket).key(key));
        } catch (S3Exception e) {
            // NoSuchKeyException is a 404 S3Exception; anything else is the store failing, and is rethrown.
            if (e.statusCode() == 404) {
                return Optional.empty();
            }
            throw e;
        }
        try (in) {
            var length = in.response().contentLength();
            if (length != null && length > maxBytes) {
                in.abort();
                throw new TooLargeException();
            }
            // Bounded even if the store under-reports the length: one byte past the limit proves it is too large.
            var bytes = in.readNBytes((int) Math.min(maxBytes + 1, Integer.MAX_VALUE - 8L));
            if (bytes.length > maxBytes) {
                in.abort();
                throw new TooLargeException();
            }
            return Optional.of(bytes);
        } catch (IOException e) {
            throw new UncheckedIOException("Reading a media object failed", e);
        }
    }

    @Override
    public void put(String key, byte[] bytes, String contentType) {
        s3.putObject(r -> r.bucket(bucket).key(key).contentType(contentType), RequestBody.fromBytes(bytes));
    }

    @Override
    public void delete(String key) {
        s3.deleteObject(r -> r.bucket(bucket).key(key));
    }

    @Override
    public Page list(String prefix, String token, int limit) {
        var page = s3.listObjectsV2(
                r -> r.bucket(bucket).prefix(prefix).maxKeys(limit).continuationToken(token));
        var objects = page.contents().stream()
                .map(o -> new Listed(o.key(), o.lastModified()))
                .toList();
        return new Page(objects, Boolean.TRUE.equals(page.isTruncated()) ? page.nextContinuationToken() : null);
    }

    /** Quiet mode: the store answers only with the keys it failed on, so a big delete has a small response. */
    @Override
    public void deleteAll(List<String> keys) {
        if (keys.isEmpty()) {
            return;
        }
        if (keys.size() > MAX_DELETE) {
            throw new IllegalArgumentException("At most " + MAX_DELETE + " keys per delete");
        }
        var ids = keys.stream()
                .map(k -> ObjectIdentifier.builder().key(k).build())
                .toList();
        var result = s3.deleteObjects(
                r -> r.bucket(bucket).delete(d -> d.objects(ids).quiet(true)));
        if (result.hasErrors() && !result.errors().isEmpty()) {
            // Codes only: keys name conversations.
            var codes = result.errors().stream().map(S3Error::code).distinct().toList();
            throw new IllegalStateException(
                    "Store failed to delete " + result.errors().size() + " of " + keys.size() + " keys: " + codes);
        }
    }

    /** Local and test stores only ({@code hdra.media.create-bucket}); prod buckets come from Terraform (story 6.2). */
    void ensureBucket() {
        try {
            s3.headBucket(r -> r.bucket(bucket));
            return;
        } catch (S3Exception e) {
            if (e.statusCode() != 404) {
                throw e;
            }
        }
        try {
            s3.createBucket(r -> r.bucket(bucket));
            log.info("Created media bucket {}", bucket);
        } catch (BucketAlreadyOwnedByYouException | BucketAlreadyExistsException e) {
            // Another replica created it first.
            log.debug("Media bucket {} already exists", bucket);
        }
    }

    private static URI toUri(URL url) {
        try {
            return url.toURI();
        } catch (URISyntaxException e) {
            // The SDK builds these URLs itself; message omitted because it would quote the signed URL.
            throw new IllegalStateException("Presigned URL is not a valid URI");
        }
    }
}
