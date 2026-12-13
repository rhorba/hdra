package ma.hdra.shared.ratelimit;

import io.lettuce.core.RedisURI;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/** Points the rate limiter at a Redis that is not there, so a test sees the fail-open path through the whole app. */
@TestConfiguration(proxyBeanMethods = false)
public class UnreachableRateLimitRedis {

    @Bean(initMethod = "start", destroyMethod = "close")
    @Primary
    LettuceRemoteBuckets unreachableRemoteBuckets() {
        return new LettuceRemoteBuckets(RedisURI.create("localhost", 1), null, RateLimitConfig.REDIS_TIMEOUT);
    }
}
