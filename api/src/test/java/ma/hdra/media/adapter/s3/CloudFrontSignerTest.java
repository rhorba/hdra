package ma.hdra.media.adapter.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.security.Signature;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

/**
 * Story 6.2: image view URLs signed for CloudFront with a canned policy, and the all-or-nothing CDN config. The key pair
 * is generated here at runtime; no key material is committed.
 */
class CloudFrontSignerTest {

    static final KeyPair KEYS = generate();
    static final String PEM = pem(KEYS);
    static final Instant NOW = Instant.parse("2026-12-21T10:00:00Z");
    static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    static final Duration TTL = Duration.ofMinutes(10);
    static final String KEY = "media/0190c7d2-aaaa-7bbb-8ccc-0123456789ab/6f1e2d3c-4b5a-4968-8776-655443322110";

    static KeyPair generate() {
        try {
            var generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static String pem(KeyPair keys) {
        var body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(keys.getPrivate().getEncoded());
        return "-----BEGIN PRIVATE KEY-----\n" + body + "\n-----END PRIVATE KEY-----\n";
    }

    static CloudFrontSigner signer(String baseUrl) {
        return CloudFrontSigner.from(new CdnProperties(baseUrl, "K2JCJMDEHXQW5F", PEM), CLOCK)
                .orElseThrow();
    }

    static Map<String, String> query(String url) {
        var query = url.substring(url.indexOf('?') + 1);
        return Arrays.stream(query.split("&"))
                .map(p -> p.split("=", 2))
                .collect(Collectors.toMap(
                        p -> p[0],
                        p -> URLDecoder.decode(p[1], StandardCharsets.UTF_8),
                        (a, b) -> b,
                        LinkedHashMap::new));
    }

    /** CloudFront's URL-safe base64: {@code +}, {@code =}, {@code /} become {@code -}, {@code _}, {@code ~}. */
    static byte[] cloudFrontBase64(String text) {
        return Base64.getDecoder()
                .decode(text.replace('-', '+').replace('_', '=').replace('~', '/'));
    }

    static boolean verifies(String resource, long expires, String signature) throws Exception {
        var policy = "{\"Statement\":[{\"Resource\":\"" + resource
                + "\",\"Condition\":{\"DateLessThan\":{\"AWS:EpochTime\":" + expires + "}}}]}";
        var verifier = Signature.getInstance("SHA1withRSA");
        verifier.initVerify(KEYS.getPublic());
        verifier.update(policy.getBytes(StandardCharsets.UTF_8));
        return verifier.verify(cloudFrontBase64(signature));
    }

    @Test
    void aSignedUrlNamesTheKeyUnderTheBaseWithACannedPolicyThatVerifies() throws Exception {
        var signed = signer("https://d111111abcdef8.cloudfront.net").sign(KEY, TTL);

        var url = signed.url().toString();
        var resource = "https://d111111abcdef8.cloudfront.net/" + KEY;
        assertThat(url).startsWith(resource + "?Expires=");
        var params = query(url);
        assertThat(params).containsOnlyKeys("Expires", "Signature", "Key-Pair-Id");
        assertThat(params.get("Key-Pair-Id")).isEqualTo("K2JCJMDEHXQW5F");
        assertThat(Long.parseLong(params.get("Expires")))
                .isEqualTo(NOW.plus(TTL).getEpochSecond());
        assertThat(verifies(resource, NOW.plus(TTL).getEpochSecond(), params.get("Signature")))
                .isTrue();
    }

    @Test
    void theSignatureDoesNotVerifyForAnotherKey() throws Exception {
        var params =
                query(signer("https://cdn.example.com").sign(KEY, TTL).url().toString());

        assertThat(verifies(
                        "https://cdn.example.com/" + KEY + "-thumb",
                        NOW.plus(TTL).getEpochSecond(),
                        params.get("Signature")))
                .isFalse();
    }

    @Test
    void itExpiresTtlAfterTheClocksNow() {
        var signed = signer("https://cdn.example.com").sign(KEY, Duration.ofMinutes(3));

        assertThat(signed.expiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(3)));
    }

    @Test
    void aTrailingSlashOrAPortOnTheBaseIsTolerated() {
        assertThat(signer("https://cdn.example.com/").sign(KEY, TTL).url().toString())
                .startsWith("https://cdn.example.com/" + KEY + "?");
        assertThat(signer("https://cdn.example.com:443").sign(KEY, TTL).url().toString())
                .startsWith("https://cdn.example.com:443/" + KEY + "?");
    }

    @Test
    void charactersNotLegalInAPathAreEncoded() {
        assertThat(signer("https://cdn.example.com").resourceUrl("media/a b?c#d%e"))
                .isEqualTo("https://cdn.example.com/media/a%20b%3Fc%23d%25e");
    }

    @Test
    void aKeyThatNeedsEncodingIsSignedAsTheEncodedPathCloudFrontSees() throws Exception {
        var signed = signer("https://cdn.example.com").sign("media/a b", TTL);

        var resource = "https://cdn.example.com/media/a%20b";
        var url = signed.url().toString();
        assertThat(url).startsWith(resource + "?Expires=");
        assertThat(verifies(resource, NOW.plus(TTL).getEpochSecond(), query(url).get("Signature")))
                .isTrue();
    }

    @Test
    void theUrlAndTheKeyAreNeverPrinted() {
        var signer = signer("https://cdn.example.com");

        assertThat(signer.toString())
                .doesNotContain("PRIVATE", PEM.lines().skip(1).findFirst().orElseThrow());
        assertThat(signer.sign(KEY, TTL).toString()).doesNotContain("Signature", "cdn.example.com");
        assertThat(new CdnProperties("https://cdn.example.com", "K2JCJMDEHXQW5F", PEM).toString())
                .contains("<redacted>")
                .doesNotContain("PRIVATE", PEM.lines().skip(1).findFirst().orElseThrow());
    }

    @Test
    void noneSetMeansNoSigner() {
        assertThat(CloudFrontSigner.from(new CdnProperties("", "", ""), CLOCK)).isEmpty();
        assertThat(CloudFrontSigner.from(new CdnProperties(null, " ", null), CLOCK))
                .isEmpty();
    }

    @Test
    void onlySomeSetFailsNamingWhatIsMissing() {
        assertThatThrownBy(() -> CloudFrontSigner.from(new CdnProperties("https://cdn.example.com", "", ""), CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("CDN_KEY_PAIR_ID")
                .hasMessageContaining("CDN_PRIVATE_KEY");
        assertThatThrownBy(() -> CloudFrontSigner.from(new CdnProperties("", "K2JCJMDEHXQW5F", PEM), CLOCK))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("missing: [CDN_BASE_URL]")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("PRIVATE KEY-----"));
    }

    @Test
    void aBaseThatIsNotHttpsHostPortFails() {
        for (var bad : new String[] {
            "http://cdn.example.com",
            "https://cdn.example.com/hdra-media",
            "https://cdn.example.com?x=1",
            "https://cdn.example.com#x",
            "https://user:pass@cdn.example.com",
            "https://cdn.example.com:8443",
            "cdn.example.com",
            "https://",
            "https://exa mple.com"
        }) {
            assertThatThrownBy(() -> CloudFrontSigner.from(new CdnProperties(bad, "K2JCJMDEHXQW5F", PEM), CLOCK))
                    .as(bad)
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("CDN_BASE_URL")
                    .hasNoCause();
        }
    }

    @Test
    void aKeyThatIsNotAPkcs8RsaPemFailsWithoutQuotingIt() throws Exception {
        var body = PEM.lines().skip(1).findFirst().orElseThrow();
        var ec = KeyPairGenerator.getInstance("EC").generateKeyPair();
        for (var bad : new String[] {
            PEM.replace("PRIVATE KEY", "RSA PRIVATE KEY"),
            body,
            PEM.replace(body, body.substring(0, 20) + "!!!!" + body.substring(24)),
            PEM.replace(body, body.substring(0, 40)),
            pem(ec)
        }) {
            assertThatThrownBy(
                            () -> CloudFrontSigner.from(new CdnProperties("https://cdn.example.com", "K", bad), CLOCK))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("CDN_PRIVATE_KEY")
                    .hasNoCause()
                    .satisfies(e -> assertThat(e.getMessage()).doesNotContain(body.substring(0, 20), "!!!!"));
        }
    }

    @Test
    void withASignerPresignGetIsTheCloudFrontUrlAndWithoutItTheS3One() {
        var properties = S3MediaConfigTest.properties("http://localhost:8333", "");
        try (var presigner = S3MediaConfig.presigner(properties, S3MediaConfigTest.KEYS)) {
            var viaCdn = new S3MediaStore(null, presigner, "hdra-media", signer("https://cdn.example.com"))
                    .presignGet(KEY, TTL);
            var viaS3 = new S3MediaStore(null, presigner, "hdra-media", null).presignGet(KEY, TTL);

            assertThat(viaCdn.url().toString()).startsWith("https://cdn.example.com/" + KEY + "?Expires=");
            assertThat(viaCdn.expiresAt()).isEqualTo(NOW.plus(TTL));
            assertThat(viaS3.url().toString())
                    .startsWith("http://localhost:8333/hdra-media/" + KEY + "?")
                    .contains("X-Amz-Expires=600");
        }
    }

    @Test
    void uploadsStillGoStraightToTheBucket() {
        var properties = S3MediaConfigTest.properties("http://localhost:8333", "");
        try (var presigner = S3MediaConfig.presigner(properties, S3MediaConfigTest.KEYS)) {
            var put = new S3MediaStore(null, presigner, "hdra-media", signer("https://cdn.example.com"))
                    .presignPut(KEY, "image/jpeg", 10, TTL);

            assertThat(put.url().toString()).startsWith("http://localhost:8333/hdra-media/" + KEY + "?");
        }
    }

    final ApplicationContextRunner context = new ApplicationContextRunner()
            .withUserConfiguration(S3MediaConfig.class)
            .withPropertyValues(
                    "hdra.media.bucket=hdra-media",
                    "hdra.media.region=eu-west-3",
                    "hdra.media.endpoint=http://localhost:8333",
                    "hdra.media.local-identity=true");

    @Test
    void startupWithNoCdnUsesS3() {
        context.run(app -> {
            assertThat(app).hasNotFailed();
            assertThat(app.getBean(S3MediaStore.class)
                            .presignGet(KEY, TTL)
                            .url()
                            .toString())
                    .startsWith("http://localhost:8333/hdra-media/");
        });
    }

    @Test
    void startupWithTheFullCdnSignsViewUrls() {
        context.withPropertyValues(
                        "hdra.media.cdn.base-url=https://cdn.example.com",
                        "hdra.media.cdn.key-pair-id=K2JCJMDEHXQW5F",
                        "hdra.media.cdn.private-key=" + PEM)
                .run(app -> {
                    assertThat(app).hasNotFailed();
                    assertThat(app.getBean(S3MediaStore.class)
                                    .presignGet(KEY, TTL)
                                    .url()
                                    .toString())
                            .startsWith("https://cdn.example.com/" + KEY + "?Expires=");
                });
    }

    @Test
    void startupWithAPartialCdnFailsWithoutQuotingTheKey() {
        context.withPropertyValues("hdra.media.cdn.private-key=" + PEM).run(app -> {
            assertThat(app).hasFailed();
            var failure = app.getStartupFailure();
            var messages = new StringBuilder();
            for (Throwable t = failure; t != null; t = t.getCause()) {
                messages.append(t.getMessage()).append('\n');
            }
            assertThat(messages.toString())
                    .contains("CDN_BASE_URL")
                    .doesNotContain(PEM.lines().skip(1).findFirst().orElseThrow());
        });
    }
}
