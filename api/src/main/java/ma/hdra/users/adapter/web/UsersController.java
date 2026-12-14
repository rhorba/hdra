package ma.hdra.users.adapter.web;

import java.util.List;
import ma.hdra.shared.ratelimit.RateLimited;
import ma.hdra.users.application.UserDirectoryService;
import ma.hdra.users.application.UserSearchException;
import ma.hdra.users.domain.UserSummary;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Story 3.0: {@code GET /api/v1/users?q=&limit=}, name prefix search for starting a chat. Any signed-in user may
 * search; results carry id and name only, at most 20, and need two characters (security doc §1).
 */
@RestController
class UsersController {

    record UsersView(List<UserSummary> users) {}

    private final UserDirectoryService directory;

    UsersController(UserDirectoryService directory) {
        this.directory = directory;
    }

    @ExceptionHandler(UserSearchException.class)
    ProblemDetail invalid(UserSearchException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, e.getMessage());
    }

    @RateLimited("search")
    @GetMapping("/api/v1/users")
    UsersView search(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String q,
            @RequestParam(defaultValue = "" + UserDirectoryService.MAX_LIMIT) int limit) {
        return new UsersView(directory.search(jwt.getSubject(), q, limit));
    }
}
