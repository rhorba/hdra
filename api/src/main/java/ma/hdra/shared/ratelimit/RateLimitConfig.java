package ma.hdra.shared.ratelimit;

import io.lettuce.core.RedisURI;
import io.lettuce.core.SslOptions;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.data.redis.autoconfigure.DataRedisProperties;
import org.springframework.boot.ssl.SslBundle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Story 4.3: one limiter for every module, over the Redis that {@code spring.data.redis.*} points at. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(RateLimitProperties.class)
class RateLimitConfig {

    /** Far below the app's 1 s Redis timeout: a slow Redis should cost a fallback, not a slow request. */
    static final Duration REDIS_TIMEOUT = Duration.ofMillis(300);

    /** Where the limiter's own connection goes, and with which TLS material ({@code null}: none or JDK defaults). */
    record RedisTarget(RedisURI uri, SslOptions sslOptions) {}

    @Bean(initMethod = "start", destroyMethod = "close")
    LettuceRemoteBuckets remoteBuckets(DataRedisConnectionDetails details, DataRedisProperties properties) {
        var target = redisTarget(details, properties.getUrl());
        return new LettuceRemoteBuckets(target.uri(), target.sslOptions(), REDIS_TIMEOUT);
    }

    @Bean
    RateLimiter rateLimiter(RateLimitProperties properties, LettuceRemoteBuckets remote, MeterRegistry meters) {
        return new RateLimiter(properties, remote, meters);
    }

    /**
     * Standalone Redis only, as deployed (compose and the shared k3s Redis). TLS as Boot's own Lettuce factory decides
     * it: an SSL bundle ({@code spring.data.redis.ssl.*}) or a {@code rediss://} URL.
     */
    static RedisTarget redisTarget(DataRedisConnectionDetails details, String url) {
        var standalone = details.getStandalone();
        if (standalone == null) {
            throw new IllegalStateException("rate limits need a standalone Redis, not sentinel or cluster");
        }
        var bundle = details.getSslBundle();
        var builder = RedisURI.builder()
                .withHost(standalone.getHost())
                .withPort(standalone.getPort())
                .withDatabase(standalone.getDatabase())
                .withSsl(bundle != null || urlUsesSsl(url));
        if (details.getPassword() != null) {
            if (details.getUsername() != null) {
                builder.withAuthentication(details.getUsername(), details.getPassword());
            } else {
                builder.withPassword(details.getPassword());
            }
        }
        return new RedisTarget(builder.build(), bundle == null ? null : sslOptions(bundle));
    }

    private static boolean urlUsesSsl(String url) {
        return url != null && url.regionMatches(true, 0, "rediss:", 0, "rediss:".length());
    }

    /** The bundle's trust and key material, protocols and ciphers, as Boot applies them to its own Lettuce client. */
    private static SslOptions sslOptions(SslBundle bundle) {
        var managers = bundle.getManagers();
        var builder = SslOptions.builder()
                .jdkSslProvider()
                .keyManager(managers.getKeyManagerFactory())
                .trustManager(managers.getTrustManagerFactory());
        var options = bundle.getOptions();
        if (options.getEnabledProtocols() != null) {
            builder.protocols(options.getEnabledProtocols());
        }
        if (options.getCiphers() != null) {
            builder.cipherSuites(options.getCiphers());
        }
        return builder.build();
    }
}
