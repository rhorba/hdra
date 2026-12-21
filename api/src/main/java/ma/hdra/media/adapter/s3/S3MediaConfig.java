package ma.hdra.media.adapter.s3;

import java.net.URI;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import ma.hdra.media.application.MediaProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProvider;
import software.amazon.awssdk.auth.credentials.AwsCredentialsProviderChain;
import software.amazon.awssdk.auth.credentials.ContainerCredentialsProvider;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.auth.credentials.EnvironmentVariableCredentialsProvider;
import software.amazon.awssdk.auth.credentials.ProfileCredentialsProvider;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.auth.credentials.SystemPropertyCredentialsProvider;
import software.amazon.awssdk.auth.credentials.WebIdentityTokenFileCredentialsProvider;
import software.amazon.awssdk.http.SdkHttpClient;
import software.amazon.awssdk.http.urlconnection.UrlConnectionHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.S3Configuration;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

/**
 * Story 4.1 / ADR-8. With no endpoint set the SDK talks to AWS S3 with its default region endpoint and credential chain
 * (prod). With an endpoint set it talks to an S3-compatible store with path-style addressing, and presigns for
 * {@code S3_PUBLIC_ENDPOINT} so browsers can reach the URLs while the API reaches the store by its own address.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({MediaProperties.class, CdnProperties.class})
class S3MediaConfig {

    private static final Logger log = LoggerFactory.getLogger(S3MediaConfig.class);

    /**
     * The local SeaweedFS identity ({@code deploy/seaweedfs/s3.json}); used only against an endpoint override with
     * {@code hdra.media.local-identity=true}, and only when no other credential source (see {@link #credentials}) has
     * keys.
     */
    static final String LOCAL_ACCESS_KEY = "hdra-local";

    static final String LOCAL_SECRET_KEY = "hdra-local-secret";

    /** One provider for the client and the presigner; Spring closes it on shutdown (the SDK clients do not). */
    @Bean
    AwsCredentialsProvider mediaS3Credentials(MediaProperties properties) {
        return credentials(properties);
    }

    /** Passed in explicitly, so the S3 client does not own it; Spring closes it on shutdown. */
    @Bean
    SdkHttpClient mediaS3HttpClient() {
        return UrlConnectionHttpClient.create();
    }

    @Bean
    S3Client mediaS3Client(
            MediaProperties properties, AwsCredentialsProvider mediaS3Credentials, SdkHttpClient mediaS3HttpClient) {
        var builder = S3Client.builder()
                .region(Region.of(properties.region()))
                .credentialsProvider(mediaS3Credentials)
                .httpClient(mediaS3HttpClient);
        if (properties.hasEndpoint()) {
            builder.endpointOverride(URI.create(properties.endpoint())).forcePathStyle(true);
        }
        return builder.build();
    }

    @Bean
    S3Presigner mediaS3Presigner(MediaProperties properties, AwsCredentialsProvider mediaS3Credentials) {
        return presigner(properties, mediaS3Credentials);
    }

    @Bean
    S3MediaStore mediaStore(
            S3Client mediaS3Client, S3Presigner mediaS3Presigner, MediaProperties properties, CdnProperties cdn) {
        var signer = CloudFrontSigner.from(cdn, Clock.systemUTC()).orElse(null);
        if (signer != null) {
            log.info("Media view URLs are CloudFront signed URLs ({})", signer);
        }
        return new S3MediaStore(mediaS3Client, mediaS3Presigner, properties.bucket(), signer);
    }

    @Bean
    ApplicationRunner mediaBucket(S3MediaStore mediaStore, MediaProperties properties) {
        return args -> {
            if (properties.createBucket()) {
                mediaStore.ensureBucket();
            }
        };
    }

    static S3Presigner presigner(MediaProperties properties, AwsCredentialsProvider credentials) {
        var builder =
                S3Presigner.builder().region(Region.of(properties.region())).credentialsProvider(credentials);
        var endpoint = properties.presignEndpoint();
        if (endpoint != null && !endpoint.isBlank()) {
            builder.endpointOverride(URI.create(endpoint))
                    .serviceConfiguration(S3Configuration.builder()
                            .pathStyleAccessEnabled(true)
                            .build());
        }
        return builder.build();
    }

    /**
     * AWS: the default chain. Local store: the same sources minus the EC2 instance-metadata lookup, which only stalls
     * off AWS (environment, system properties, profile file, web identity, container). With
     * {@code hdra.media.local-identity} the local identity comes last; without it, missing keys fail the first S3 call. A
     * source that cannot even be built is skipped.
     */
    static AwsCredentialsProvider credentials(MediaProperties properties) {
        if (!properties.hasEndpoint()) {
            return DefaultCredentialsProvider.builder().build();
        }
        return localChain(
                List.of(
                        EnvironmentVariableCredentialsProvider::create,
                        SystemPropertyCredentialsProvider::create,
                        ProfileCredentialsProvider::create,
                        WebIdentityTokenFileCredentialsProvider::create,
                        () -> ContainerCredentialsProvider.builder().build()),
                properties.localIdentity());
    }

    /** {@code sources} in order, each skipped if building it throws, then the local identity when asked for. */
    static AwsCredentialsProvider localChain(List<Supplier<AwsCredentialsProvider>> sources, boolean localIdentity) {
        var providers = new ArrayList<AwsCredentialsProvider>();
        for (var source : sources) {
            try {
                providers.add(source.get());
            } catch (RuntimeException e) {
                log.debug(
                        "Skipping a media credential source that cannot be built: {}",
                        e.getClass().getSimpleName());
            }
        }
        if (localIdentity) {
            providers.add(
                    StaticCredentialsProvider.create(AwsBasicCredentials.create(LOCAL_ACCESS_KEY, LOCAL_SECRET_KEY)));
        }
        return AwsCredentialsProviderChain.builder()
                .credentialsProviders(providers)
                .build();
    }
}
