package ma.hdra.messaging.adapter.web;

import ma.hdra.messaging.application.ConversationRuleException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/** Maps conversation rule violations to RFC 9457 problem responses. */
@RestControllerAdvice(assignableTypes = ConversationController.class)
class ConversationErrors {

    @ExceptionHandler
    ProblemDetail onRuleViolation(ConversationRuleException e) {
        var status = switch (e.kind()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case CONFLICT -> HttpStatus.CONFLICT;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }
}
