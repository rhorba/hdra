package ma.hdra.media.adapter.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.net.URI;
import java.util.Map;
import ma.hdra.media.application.MediaRuleException;
import ma.hdra.media.application.PresignService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Story 4.1: {@code POST /api/v1/media/presign}. A member gets a 10-minute PUT URL to upload one image of the declared
 * type and size straight to the store. Anyone else gets the same 404 as an unknown or malformed id, so conversations
 * cannot be probed (security doc §1).
 */
@RestController
class MediaController {

    /** The id is not pattern-checked here: a malformed one must get the same 404 as a non-member. */
    record PresignRequest(
            @NotBlank String conversationId,
            @NotBlank String mime,
            @NotNull Long size) {}

    /** {@code expiresAt} is epoch milliseconds. */
    record PresignView(String mediaId, URI uploadUrl, String method, Map<String, String> headers, long expiresAt) {

        static PresignView of(PresignService.Upload upload) {
            return new PresignView(
                    upload.mediaId(),
                    upload.uploadUrl(),
                    upload.method(),
                    upload.headers(),
                    upload.expiresAt().toEpochMilli());
        }

        /** The URL is a bearer credential, so it is never printed. */
        @Override
        public String toString() {
            return "PresignView[mediaId=" + mediaId + ", expiresAt=" + expiresAt + "]";
        }
    }

    private final PresignService presign;

    MediaController(PresignService presign) {
        this.presign = presign;
    }

    @ExceptionHandler
    ProblemDetail onRuleViolation(MediaRuleException e) {
        var status = switch (e.kind()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
        };
        return ProblemDetail.forStatusAndDetail(status, e.getMessage());
    }

    @PostMapping("/api/v1/media/presign")
    PresignView presign(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PresignRequest request) {
        return PresignView.of(
                presign.presign(jwt.getSubject(), request.conversationId(), request.mime(), request.size()));
    }
}
