package ma.hdra.media.application;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Story 4.1. Endpoints left blank mean AWS defaults (prod); set, they point at an S3-compatible store (ADR-8) with
 * path-style addressing.
 *
 * @param bucket where media objects live ({@code S3_BUCKET})
 * @param region signing region ({@code S3_REGION})
 * @param endpoint the store as the API reaches it ({@code S3_ENDPOINT}, e.g. {@code http://seaweedfs:8333} in compose)
 * @param publicEndpoint the store as browsers reach it, used as the host of presigned URLs ({@code S3_PUBLIC_ENDPOINT});
 *     blank means {@code endpoint}
 * @param createBucket create {@code bucket} at startup when missing ({@code S3_CREATE_BUCKET}; local and tests only)
 * @param localIdentity with an endpoint set, fall back to the local SeaweedFS identity when no credential source has
 *     keys ({@code S3_LOCAL_IDENTITY}; local and tests only, off by default so missing keys fail loudly)
 * @param maxBytes largest upload a presigned URL allows (security doc: 5 MB)
 * @param allowedTypes the only content types a presigned URL may carry (security doc: jpeg, png, webp)
 * @param urlTtl how long a presigned URL works (security doc: 10 minutes)
 */
@ConfigurationProperties("hdra.media")
public record MediaProperties(
        String bucket,
        String region,
        @DefaultValue("") String endpoint,
        @DefaultValue("") String publicEndpoint,
        @DefaultValue("false") boolean createBucket,
        @DefaultValue("false") boolean localIdentity,
        @DefaultValue("5242880") long maxBytes,

        @DefaultValue({"image/jpeg", "image/png", "image/webp"})
        List<String> allowedTypes,

        @DefaultValue("10m") Duration urlTtl) {

    /** True when the store is not AWS itself but an S3-compatible one at {@link #endpoint}. */
    public boolean hasEndpoint() {
        return endpoint != null && !endpoint.isBlank();
    }

    /** The host presigned URLs are built for: {@link #publicEndpoint}, else {@link #endpoint}; blank for AWS. */
    public String presignEndpoint() {
        return publicEndpoint != null && !publicEndpoint.isBlank() ? publicEndpoint : endpoint;
    }
}
