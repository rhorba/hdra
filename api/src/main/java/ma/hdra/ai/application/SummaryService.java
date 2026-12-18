package ma.hdra.ai.application;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import ma.hdra.ai.application.AiSummaryPort.TranscriptLine;
import ma.hdra.messaging.CatchUp;
import ma.hdra.messaging.CatchUp.Line;
import ma.hdra.shared.flags.FeatureFlags;
import ma.hdra.users.UserDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Story 5.2: "summarise what I missed" in a group (ADR-6). Checks run in this order, and each stops the request before
 * anything after it happens:
 *
 * <ol>
 *   <li>membership (404, as on every conversation route) and GROUP with summaries on (409), by messaging's rules;
 *   <li>the {@code ai-summary} flag for the caller (403);
 *   <li>the unread window; nothing readable unread answers an empty summary, without the model or the quota; then the
 *       senders' display names, so the transcript is complete before anything is charged;
 *   <li>the daily quota (429; the store down fails closed with 503, as the quota is the cost guard);
 *   <li>the provider, behind the breaker and time limit (503). Any failure after the take refunds the summary; an empty
 *       answer is a provider failure.
 * </ol>
 *
 * <p>Nothing is stored. Message text, prompts and summaries are never logged: only ids, counts, outcome and latency.
 */
public class SummaryService {

    public static final String FLAG = "ai-summary";

    /** Shown for a sender the directory does not know; the id itself is not sent to the provider. */
    static final String UNKNOWN_SENDER = "Member";

    private static final Logger log = LoggerFactory.getLogger(SummaryService.class);

    /** The answer. All but {@code messageCount} are null when there was nothing to summarise. */
    public record Summary(String summary, int messageCount, Long fromSeq, Long toSeq) {

        static final Summary EMPTY = new Summary(null, 0, null, null);

        @Override
        public String toString() {
            return "Summary[" + (summary == null ? "none" : summary.length() + " chars") + ", messageCount="
                    + messageCount + ", fromSeq=" + fromSeq + ", toSeq=" + toSeq + "]";
        }
    }

    private final CatchUp catchUp;
    private final FeatureFlags flags;
    private final UserDirectory users;
    private final DailyQuota quota;
    private final ProviderGuard guard;
    private final AiSummaryPort port;
    private final Duration retryAfter;
    private final MeterRegistry meters;

    public SummaryService(
            CatchUp catchUp,
            FeatureFlags flags,
            UserDirectory users,
            DailyQuota quota,
            ProviderGuard guard,
            AiSummaryPort port,
            AiProperties properties,
            MeterRegistry meters) {
        this.catchUp = catchUp;
        this.flags = flags;
        this.users = users;
        this.quota = quota;
        this.guard = guard;
        this.port = port;
        this.retryAfter = properties.breaker().openFor();
        this.meters = meters;
    }

    /**
     * @throws CatchUp.Refused not a member, unknown or malformed id (NOT_FOUND); DIRECT or not opted in (CONFLICT)
     * @param afterSeq the client's read cursor when it opened the conversation, or null for the stored one
     * @throws SummaryRefused flag off, quota used up, or the provider unavailable
     */
    public Summary summarise(String userId, String requestedId, Long afterSeq) {
        // The stored id from here on: requestedId comes from the path and is never logged.
        String conversationId = catchUp.ensureSummarisable(userId, requestedId);
        if (!flags.isOn(FLAG, userId)) {
            throw SummaryRefused.flagOff();
        }
        var window = catchUp.unread(userId, conversationId, afterSeq).lines();
        var lines = fitted(window);
        if (lines.isEmpty()) {
            count("empty");
            return Summary.EMPTY;
        }
        var transcript = transcript(lines);
        var granted = take(userId, conversationId);
        long started = System.nanoTime();
        String text;
        try {
            // Cleaned and checked on the provider's thread, so an empty answer is a failure the breaker counts.
            text = guard.call(() -> {
                var answer = SummaryPrompt.answer(port.summarise(transcript));
                if (answer.isEmpty()) {
                    throw new IllegalStateException("empty answer");
                }
                return answer;
            });
        } catch (ProviderGuard.Unavailable e) {
            refund(granted, conversationId);
            count("unavailable");
            log.warn(
                    "AI summary unavailable: conversationId={} messages={} cause={} latencyMs={}",
                    conversationId,
                    lines.size(),
                    e.getMessage(),
                    millisSince(started));
            throw SummaryRefused.unavailable(retryAfter);
        } catch (RuntimeException e) {
            // Anything else after the take: the summary was not delivered, so it is not charged.
            refund(granted, conversationId);
            throw e;
        }
        count("ok");
        log.info(
                "AI summary: conversationId={} messages={} chars={} latencyMs={}",
                conversationId,
                lines.size(),
                text.length(),
                millisSince(started));
        return new Summary(
                text, lines.size(), lines.getFirst().seq(), lines.getLast().seq());
    }

    /** A readable line with its text already cleaned for the transcript. */
    private record Cleaned(long seq, String senderId, String text) {}

    /**
     * The newest lines that fit the transcript budget, texts cleaned; a text that is nothing but control characters is
     * dropped. Names are budgeted at their longest, so the transcript built from these always fits.
     */
    private static List<Cleaned> fitted(List<Line> window) {
        var cleaned = window.stream()
                .map(l -> new Cleaned(l.seq(), l.senderId(), SummaryPrompt.clean(l.text(), SummaryPrompt.MAX_LINE)))
                .filter(c -> !c.text().isBlank())
                .toList();
        var longestName = "n".repeat(SummaryPrompt.MAX_NAME);
        int kept = SummaryPrompt.fit(cleaned.stream()
                .map(c -> new TranscriptLine(longestName, c.text()))
                .toList());
        return cleaned.subList(cleaned.size() - kept, cleaned.size());
    }

    private List<TranscriptLine> transcript(List<Cleaned> lines) {
        var names =
                users.namesOf(lines.stream().map(Cleaned::senderId).distinct().toList());
        return lines.stream()
                .map(l -> {
                    var name = SummaryPrompt.name(names.get(l.senderId()));
                    return new TranscriptLine(name.isEmpty() ? UNKNOWN_SENDER : name, l.text());
                })
                .toList();
    }

    private DailyQuota.Granted take(String userId, String conversationId) {
        DailyQuota.Outcome outcome;
        try {
            outcome = quota.take(userId);
        } catch (RuntimeException e) {
            // Fail closed: without the count there is no cost guard. No user content, no user id.
            count("unavailable");
            log.warn(
                    "AI summary quota store unreachable, refusing: conversationId={} cause={}",
                    conversationId,
                    e.getClass().getSimpleName());
            throw SummaryRefused.unavailable(retryAfter);
        }
        return switch (outcome) {
            case DailyQuota.Granted granted -> granted;
            case DailyQuota.Exhausted exhausted -> {
                count("quota");
                throw SummaryRefused.quota(exhausted.retryAfter());
            }
        };
    }

    private void refund(DailyQuota.Granted granted, String conversationId) {
        try {
            quota.refund(granted);
        } catch (RuntimeException e) {
            log.warn(
                    "AI summary quota not refunded: conversationId={} cause={}",
                    conversationId,
                    e.getClass().getSimpleName());
        }
    }

    private void count(String outcome) {
        meters.counter("hdra.ai.summary", "outcome", outcome).increment();
    }

    private static long millisSince(long started) {
        return Duration.ofNanos(System.nanoTime() - started).toMillis();
    }
}
