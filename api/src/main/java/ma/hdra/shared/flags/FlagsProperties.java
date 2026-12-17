package ma.hdra.shared.flags;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Bound from {@code hdra.flags.*}.
 *
 * @param cacheTtl how long a snapshot of the flags is served before it is read again; must be positive
 */
@ConfigurationProperties("hdra.flags")
record FlagsProperties(@DefaultValue("30s") Duration cacheTtl) {

    FlagsProperties {
        if (cacheTtl == null || !cacheTtl.isPositive()) {
            throw new IllegalArgumentException("hdra.flags.cache-ttl must be positive");
        }
    }
}
