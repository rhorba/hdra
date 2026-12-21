package ma.hdra.media.adapter.s3;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Story 6.2: the CloudFront distribution in front of the media bucket. All three set, image view URLs are CloudFront
 * signed URLs (canned policy); none set, they stay S3 presigned GETs (local SeaweedFS, compose, tests). Anything in
 * between fails startup (see {@link CloudFrontSigner#from}).
 *
 * @param baseUrl the distribution as browsers reach it, {@code https://host[:port]} with no path ({@code CDN_BASE_URL})
 * @param keyPairId the id of the public key in the distribution's trusted key group ({@code CDN_KEY_PAIR_ID})
 * @param privateKey PEM text of the matching RSA private key, PKCS#8 ({@code CDN_PRIVATE_KEY}); never printed
 */
@ConfigurationProperties("hdra.media.cdn")
record CdnProperties(
        @DefaultValue("") String baseUrl,
        @DefaultValue("") String keyPairId,
        @DefaultValue("") String privateKey) {

    /** The private key is a signing credential: only whether it is set is shown. */
    @Override
    public String toString() {
        return "CdnProperties[baseUrl=" + baseUrl + ", keyPairId=" + keyPairId + ", privateKey="
                + (privateKey == null || privateKey.isBlank() ? "<unset>" : "<redacted>") + "]";
    }
}
