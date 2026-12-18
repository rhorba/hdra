package ma.hdra.ai.application;

import java.time.Duration;

/** Story 5.2: a summary the caller cannot have now; the web adapter maps {@link Kind} to a status. */
public class SummaryRefused extends RuntimeException {

    public enum Kind {
        /** The {@code ai-summary} flag is off for the caller: 403. */
        FLAG_OFF,
        /** The day's allowance is used up: 429 until the next UTC midnight. */
        QUOTA,
        /** The provider (or the quota store) is down, slow, or the breaker is open: 503. */
        UNAVAILABLE
    }

    private final Kind kind;
    private final Duration retryAfter;

    private SummaryRefused(Kind kind, String message, Duration retryAfter) {
        super(message, null, false, false);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    public Kind kind() {
        return kind;
    }

    /** Null for {@link Kind#FLAG_OFF}. */
    public Duration retryAfter() {
        return retryAfter;
    }

    static SummaryRefused flagOff() {
        return new SummaryRefused(Kind.FLAG_OFF, "Summaries are not available to you yet.", null);
    }

    static SummaryRefused quota(Duration retryAfter) {
        return new SummaryRefused(Kind.QUOTA, "Daily summary limit reached, try again tomorrow.", retryAfter);
    }

    static SummaryRefused unavailable(Duration retryAfter) {
        return new SummaryRefused(Kind.UNAVAILABLE, "Summary unavailable, try again later.", retryAfter);
    }
}
