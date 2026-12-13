package ma.hdra.shared.ratelimit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.boot.data.redis.autoconfigure.DataRedisConnectionDetails;
import org.springframework.boot.ssl.SslBundle;

/** Story 4.3: the limiter's own connection goes where Boot's does, with the same credentials and TLS. */
class RateLimitConfigTest {

    record Details(String username, String password, SslBundle bundle, boolean standalone)
            implements DataRedisConnectionDetails {

        @Override
        public String getUsername() {
            return username;
        }

        @Override
        public String getPassword() {
            return password;
        }

        @Override
        public SslBundle getSslBundle() {
            return bundle;
        }

        @Override
        public Standalone getStandalone() {
            return standalone ? Standalone.of("redis.internal", 6390, 2) : null;
        }

        @Override
        public Sentinel getSentinel() {
            return standalone
                    ? null
                    : new Sentinel() {
                        @Override
                        public int getDatabase() {
                            return 0;
                        }

                        @Override
                        public String getMaster() {
                            return "mymaster";
                        }

                        @Override
                        public List<Node> getNodes() {
                            return List.of(new Node("sentinel", 26379));
                        }

                        @Override
                        public String getUsername() {
                            return null;
                        }

                        @Override
                        public String getPassword() {
                            return null;
                        }
                    };
        }
    }

    static Details plain() {
        return new Details(null, null, null, true);
    }

    @Test
    void takesHostPortAndDatabaseWithoutTlsOrCredentials() {
        var target = RateLimitConfig.redisTarget(plain(), "redis://localhost:6380");

        assertThat(target.uri().getHost()).isEqualTo("redis.internal");
        assertThat(target.uri().getPort()).isEqualTo(6390);
        assertThat(target.uri().getDatabase()).isEqualTo(2);
        assertThat(target.uri().isSsl()).isFalse();
        assertThat(target.uri()
                        .getCredentialsProvider()
                        .resolveCredentials()
                        .block()
                        .hasPassword())
                .isFalse();
        assertThat(target.sslOptions()).isNull();
    }

    @Test
    void usesUsernameAndPassword() {
        var credentials = RateLimitConfig.redisTarget(new Details("app", "s3cret", null, true), null)
                .uri()
                .getCredentialsProvider()
                .resolveCredentials()
                .block();

        assertThat(credentials.getUsername()).isEqualTo("app");
        assertThat(credentials.getPassword()).containsExactly("s3cret".toCharArray());
    }

    @Test
    void usesAPasswordAlone() {
        var credentials = RateLimitConfig.redisTarget(new Details(null, "s3cret", null, true), null)
                .uri()
                .getCredentialsProvider()
                .resolveCredentials()
                .block();

        assertThat(credentials.hasUsername()).isFalse();
        assertThat(credentials.getPassword()).containsExactly("s3cret".toCharArray());
    }

    @Test
    void anSslBundleTurnsOnTlsWithItsMaterial() {
        var target = RateLimitConfig.redisTarget(new Details(null, null, SslBundle.systemDefault(), true), null);

        assertThat(target.uri().isSsl()).isTrue();
        assertThat(target.sslOptions()).isNotNull();
    }

    @Test
    void aRedissUrlTurnsOnTlsWithTheJdkDefaults() {
        var target = RateLimitConfig.redisTarget(plain(), "rediss://user:pw@redis.internal:6390");

        assertThat(target.uri().isSsl()).isTrue();
        assertThat(target.sslOptions()).isNull();
    }

    @Test
    void sentinelOrClusterIsRefused() {
        assertThatThrownBy(() -> RateLimitConfig.redisTarget(new Details(null, null, null, false), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("standalone");
    }
}
