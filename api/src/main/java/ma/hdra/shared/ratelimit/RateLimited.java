package ma.hdra.shared.ratelimit;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Puts a REST handler (or every handler of a controller) under the per-user limit {@code hdra.rate-limits.<value>}
 * (story 4.3). Every {@code /api/**} handler names one, so a new route has to choose its class; a scope with no
 * configured limit fails startup. Over the limit the caller gets 429 with {@code Retry-After}. It only takes effect on
 * handlers under {@code /api/**}, where the interceptor is registered.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.TYPE})
public @interface RateLimited {

    /** The scope, e.g. {@code search} or {@code read}: a key under {@code hdra.rate-limits}. */
    String value();
}
