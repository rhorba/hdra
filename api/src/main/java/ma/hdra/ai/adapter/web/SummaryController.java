package ma.hdra.ai.adapter.web;

import jakarta.validation.constraints.Min;
import ma.hdra.ai.application.SummaryRefused;
import ma.hdra.ai.application.SummaryService;
import ma.hdra.messaging.CatchUp;
import ma.hdra.shared.ratelimit.RateLimited;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Story 5.2, system design §REST: {@code POST /api/v1/conversations/{id}/summary}, no body, optional
 * {@code ?afterSeq=} (the client's read cursor when it opened the conversation; negative or not a number 400). 200 with
 * the summary of the caller's unread messages (or {@code summary: null} when nothing is unread); non-member, removed, unknown or
 * malformed id 404 with the same problem as every conversation route; DIRECT or not opted in 409; flag off 403; daily
 * limit 429 with {@code Retry-After} (seconds to the next UTC midnight); provider or quota store unavailable 503 with
 * {@code Retry-After}. The summary is plain text, for the caller only, and stored nowhere (security doc §2).
 */
@RestController
class SummaryController {

    record SummaryView(String summary, int messageCount, Long fromSeq, Long toSeq) {

        static SummaryView of(SummaryService.Summary s) {
            return new SummaryView(s.summary(), s.messageCount(), s.fromSeq(), s.toSeq());
        }

        /** The summary is message content: shown by length only. */
        @Override
        public String toString() {
            return "SummaryView[" + (summary == null ? "none" : summary.length() + " chars") + ", messageCount="
                    + messageCount + ", fromSeq=" + fromSeq + ", toSeq=" + toSeq + "]";
        }
    }

    private final SummaryService summaries;

    SummaryController(SummaryService summaries) {
        this.summaries = summaries;
    }

    @RateLimited("write")
    @PostMapping("/api/v1/conversations/{id}/summary")
    SummaryView summarise(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestParam(required = false) @Min(0) Long afterSeq) {
        return SummaryView.of(summaries.summarise(jwt.getSubject(), id, afterSeq));
    }

    /** The same status and problem body as {@code ConversationErrors} gives every other conversation route. */
    @ExceptionHandler
    ResponseEntity<ProblemDetail> onConversationRule(CatchUp.Refused e) {
        var status = switch (e.kind()) {
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(ProblemDetail.forStatusAndDetail(status, e.getMessage()));
    }

    @ExceptionHandler
    ResponseEntity<ProblemDetail> onRefused(SummaryRefused e) {
        var status = switch (e.kind()) {
            case FLAG_OFF -> HttpStatus.FORBIDDEN;
            case QUOTA -> HttpStatus.TOO_MANY_REQUESTS;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        var response = ResponseEntity.status(status);
        if (e.retryAfter() != null) {
            response.header(
                    HttpHeaders.RETRY_AFTER,
                    Long.toString(Math.max(1, e.retryAfter().toSeconds())));
        }
        return response.body(ProblemDetail.forStatusAndDetail(status, e.getMessage()));
    }
}
