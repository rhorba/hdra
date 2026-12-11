package ma.hdra.media.adapter.s3;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;
import ma.hdra.media.application.MediaProperties;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.exception.SdkClientException;

/** Story 4.1: which host presigned URLs name, and which credentials sign them (all offline: presigning is local). */
class S3MediaConfigTest {

    static final StaticCredentialsProvider KEYS =
            StaticCredentialsProvider.create(AwsBasicCredentials.create("k", "s"));

    static final Supplier<AwsCredentialsProvider> BROKEN = () -> {
        throw new IllegalStateException("no profile file");
    };

    static final Supplier<AwsCredentialsProvider> EMPTY = () -> () -> {
        throw SdkClientException.create("no keys here");
    };

    static MediaProperties properties(String endpoint, String publicEndpoint) {
        return properties(endpoint, publicEndpoint, false);
    }

    static MediaProperties properties(String endpoint, String publicEndpoint, boolean localIdentity) {
        return new MediaProperties(
                "hdra-media",
                "eu-west-3",
                endpoint,
                publicEndpoint,
                false,
                localIdentity,
                5_242_880,
                List.of("image/jpeg"),
                Duration.ofMinutes(10));
    }

    static String presignedPut(MediaProperties properties) {
        try (var presigner = S3MediaConfig.presigner(properties, KEYS)) {
            var store = new S3MediaStore(null, presigner, properties.bucket());
            return store.presignPut("media/c/m", "image/jpeg", 10, Duration.ofMinutes(10))
                    .url()
                    .toString();
        }
    }

    @Test
    void urlsNameThePublicEndpointPathStyleWhileTheServerUsesItsOwn() {
        var url = presignedPut(properties("http://seaweedfs:8333", "http://localhost:8333"));

        assertThat(url).startsWith("http://localhost:8333/hdra-media/media/c/m?");
    }

    @Test
    void withoutAPublicEndpointUrlsNameTheEndpoint() {
        var url = presignedPut(properties("http://localhost:8333", ""));

        assertThat(url).startsWith("http://localhost:8333/hdra-media/media/c/m?");
    }

    @Test
    void withoutEndpointsUrlsNameAwsS3VirtualHostStyle() {
        var url = presignedPut(properties("", ""));

        assertThat(url).startsWith("https://hdra-media.s3.eu-west-3.amazonaws.com/media/c/m?");
    }

    @Test
    void aPresignedGetIsValidForTheGivenTime() {
        var properties = properties("http://localhost:8333", "");
        try (var presigner = S3MediaConfig.presigner(properties, KEYS)) {
            var get = new S3MediaStore(null, presigner, "hdra-media").presignGet("media/c/m", Duration.ofMinutes(10));

            assertThat(get.url().toString())
                    .startsWith("http://localhost:8333/hdra-media/media/c/m?")
                    .contains("X-Amz-Expires=600");
        }
    }

    @Test
    void awsUsesTheDefaultCredentialChain() {
        assertThat(S3MediaConfig.credentials(properties("", ""))).isInstanceOf(DefaultCredentialsProvider.class);
    }

    /** A dev machine or CI runner with no keys: no env, no system property, no profile file, no web identity. */
    static boolean noKeysAnywhere() {
        return System.getenv("AWS_ACCESS_KEY_ID") == null
                && System.getProperty("aws.accessKeyId") == null
                && System.getenv("AWS_WEB_IDENTITY_TOKEN_FILE") == null
                && System.getenv("AWS_CONTAINER_CREDENTIALS_RELATIVE_URI") == null
                && System.getenv("AWS_CONTAINER_CREDENTIALS_FULL_URI") == null
                && !Files.exists(Path.of(System.getProperty("user.home"), ".aws", "credentials"));
    }

    @Test
    void aLocalStoreWithLocalIdentityFallsBackToItWhenNoKeysAreSet() {
        assumeTrue(noKeysAnywhere());

        var identity = S3MediaConfig.credentials(properties("http://localhost:8333", "", true))
                .resolveCredentials();

        assertThat(identity.accessKeyId()).isEqualTo("hdra-local");
        assertThat(identity.secretAccessKey()).isEqualTo("hdra-local-secret");
    }

    @Test
    void aLocalStoreWithoutLocalIdentityFailsLoudlyWhenNoKeysAreSet() {
        assumeTrue(noKeysAnywhere());

        var credentials = S3MediaConfig.credentials(properties("http://localhost:8333", "", false));

        assertThatThrownBy(credentials::resolveCredentials).isInstanceOf(SdkClientException.class);
    }

    @Test
    void aLocalChainSkipsSourcesThatCannotBeBuiltAndPrefersEarlierOnes() {
        assertThat(S3MediaConfig.localChain(List.of(BROKEN, EMPTY), true)
                        .resolveCredentials()
                        .accessKeyId())
                .isEqualTo("hdra-local");
        assertThat(S3MediaConfig.localChain(List.of(BROKEN, () -> KEYS), true)
                        .resolveCredentials()
                        .accessKeyId())
                .isEqualTo("k");
    }

    @Test
    void withoutLocalIdentityTheChainHasNoStaticFallback() {
        var chain = S3MediaConfig.localChain(List.of(BROKEN, EMPTY), false);

        assertThatThrownBy(chain::resolveCredentials).isInstanceOf(SdkClientException.class);
        assertThat(S3MediaConfig.localChain(List.of(BROKEN, () -> KEYS), false)
                        .resolveCredentials()
                        .accessKeyId())
                .isEqualTo("k");
    }
}
