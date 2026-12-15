package ma.hdra.messaging.adapter.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ma.hdra.messaging.application.ConversationRuleException;
import ma.hdra.messaging.application.ConversationRuleException.Kind;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;

class ConversationErrorsTest {

    final ConversationErrors errors = new ConversationErrors();

    static ConversationRuleException rule(Kind kind) {
        var e = mock(ConversationRuleException.class);
        when(e.kind()).thenReturn(kind);
        when(e.getMessage()).thenReturn("detail for " + kind);
        return e;
    }

    @Test
    void unavailableAnswers503WithRetryAfter() {
        var response = errors.onRuleViolation(rule(Kind.UNAVAILABLE));

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("1");
        assertThat(response.getBody().getDetail()).isEqualTo("detail for UNAVAILABLE");
        assertThat(response.getBody().getStatus()).isEqualTo(503);
    }

    @Test
    void otherKindsKeepTheirStatusAndCarryNoRetryAfter() {
        assertThat(statusOf(Kind.INVALID)).isEqualTo(400);
        assertThat(statusOf(Kind.NOT_FOUND)).isEqualTo(404);
        assertThat(statusOf(Kind.FORBIDDEN)).isEqualTo(403);
        assertThat(statusOf(Kind.CONFLICT)).isEqualTo(409);
        assertThat(errors.onRuleViolation(rule(Kind.CONFLICT)).getHeaders().containsHeader(HttpHeaders.RETRY_AFTER))
                .isFalse();
    }

    int statusOf(Kind kind) {
        return errors.onRuleViolation(rule(kind)).getStatusCode().value();
    }
}
