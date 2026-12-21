package ma.hdra.media.adapter.s3;

import java.net.URI;
import java.net.URISyntaxException;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.PrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Clock;
import java.time.Duration;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Optional;
import ma.hdra.media.application.MediaStore.Presigned;
import software.amazon.awssdk.services.cloudfront.CloudFrontUtilities;
import software.amazon.awssdk.services.cloudfront.model.CannedSignerRequest;

/**
 * Story 6.2: signs image view URLs for the CloudFront distribution in front of the media bucket, with a canned policy
 * (one URL, one expiry). The origin is the bucket root, so the URL of a key is {@code <base>/<key>}. Signing is local:
 * no call leaves the process. The private key is never logged or printed, and no error quotes it.
 */
final class CloudFrontSigner {

    private static final String PEM_BEGIN = "-----BEGIN PRIVATE KEY-----";
    private static final String PEM_END = "-----END PRIVATE KEY-----";

    private final CloudFrontUtilities cloudFront = CloudFrontUtilities.create();
    private final URI base;
    private final String keyPairId;
    private final PrivateKey privateKey;
    private final Clock clock;

    private CloudFrontSigner(URI base, String keyPairId, PrivateKey privateKey, Clock clock) {
        this.base = base;
        this.keyPairId = keyPairId;
        this.privateKey = privateKey;
        this.clock = clock;
    }

    /**
     * A signer when all of {@code properties} are set, empty when none are.
     *
     * @throws IllegalStateException when only some are set, the base URL is not {@code https://host} (port 443 at most: CloudFront
     *     serves HTTPS on no other), or the key
     *     is not a PKCS#8 RSA PEM; the message names the problem, never the key
     */
    static Optional<CloudFrontSigner> from(CdnProperties properties, Clock clock) {
        var missing = new ArrayList<String>();
        if (blank(properties.baseUrl())) {
            missing.add("CDN_BASE_URL");
        }
        if (blank(properties.keyPairId())) {
            missing.add("CDN_KEY_PAIR_ID");
        }
        if (blank(properties.privateKey())) {
            missing.add("CDN_PRIVATE_KEY");
        }
        if (missing.size() == 3) {
            return Optional.empty();
        }
        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "CloudFront signing needs CDN_BASE_URL, CDN_KEY_PAIR_ID and CDN_PRIVATE_KEY all set, or none; missing: "
                            + missing);
        }
        return Optional.of(new CloudFrontSigner(
                base(properties.baseUrl().strip()),
                properties.keyPairId().strip(),
                privateKey(properties.privateKey()),
                clock));
    }

    /** A URL for {@code key} that CloudFront serves until now + {@code ttl} (whole seconds, as the policy counts). */
    Presigned sign(String key, Duration ttl) {
        var expiresAt = clock.instant().plus(ttl).truncatedTo(ChronoUnit.SECONDS);
        var request = CannedSignerRequest.builder()
                .resourceUrl(resourceUrl(key))
                .keyPairId(keyPairId)
                .privateKey(privateKey)
                .expirationDate(expiresAt)
                .build();
        var signed = cloudFront.getSignedUrlWithCannedPolicy(request);
        return new Presigned(URI.create(signed.url()), expiresAt);
    }

    /** {@code <base>/<key>}, with any character not legal in a URL path percent-encoded. */
    String resourceUrl(String key) {
        try {
            return new URI(base.getScheme(), null, base.getHost(), base.getPort(), "/" + key, null, null)
                    .toASCIIString();
        } catch (URISyntaxException e) {
            // Message omitted: keys name conversations.
            throw new IllegalArgumentException("Media key cannot form a URL path");
        }
    }

    @Override
    public String toString() {
        return "CloudFrontSigner[base=" + base + ", keyPairId=" + keyPairId + "]";
    }

    private static URI base(String url) {
        URI uri;
        try {
            uri = new URI(url);
        } catch (URISyntaxException e) {
            throw new IllegalStateException("CDN_BASE_URL is not a valid URL");
        }
        var path = uri.getRawPath();
        if (!"https".equalsIgnoreCase(uri.getScheme())
                || uri.getHost() == null
                || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null
                || uri.getRawFragment() != null
                || (uri.getPort() != -1 && uri.getPort() != 443)
                || (path != null && !path.isEmpty() && !path.equals("/"))) {
            throw new IllegalStateException(
                    "CDN_BASE_URL must be https://host (port 443 at most), with no path, query or fragment");
        }
        return uri;
    }

    /** Causes are dropped: a Base64 or key-spec error can quote bytes of the key. */
    private static PrivateKey privateKey(String pem) {
        var text = pem.strip();
        if (!text.startsWith(PEM_BEGIN) || !text.endsWith(PEM_END)) {
            throw new IllegalStateException(
                    "CDN_PRIVATE_KEY must be a PKCS#8 PEM (-----BEGIN PRIVATE KEY-----); convert"
                            + " a PKCS#1 key with: openssl pkcs8 -topk8 -nocrypt");
        }
        var body = text.substring(PEM_BEGIN.length(), text.length() - PEM_END.length())
                .replaceAll("\\s", "");
        byte[] der;
        try {
            der = Base64.getDecoder().decode(body);
        } catch (IllegalArgumentException e) {
            throw new IllegalStateException("CDN_PRIVATE_KEY is not valid PEM (bad base64)");
        }
        try {
            return KeyFactory.getInstance("RSA").generatePrivate(new PKCS8EncodedKeySpec(der));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("CDN_PRIVATE_KEY is not a PKCS#8 RSA private key");
        }
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
