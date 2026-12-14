package ma.hdra.presence.adapter.web;

import java.time.Instant;
import java.util.List;
import ma.hdra.gateway.PresenceLookup;
import ma.hdra.messaging.ConversationMembers;
import ma.hdra.shared.ratelimit.RateLimited;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * Story 2.3: {@code GET /api/v1/conversations/{id}/presence}, the other members' online state and last seen. Clients ask
 * when a chat opens and every 30 s while it stays open. Members only: anyone else gets the same 404 as an unknown id,
 * so neither conversations nor anyone's presence can be probed (security doc §1).
 */
@RestController
class PresenceController {

    record MemberPresence(String userId, boolean online, Instant lastSeenAt) {}

    record PresenceView(List<MemberPresence> members) {}

    private final ConversationMembers members;
    private final PresenceLookup presence;

    PresenceController(ConversationMembers members, PresenceLookup presence) {
        this.members = members;
        this.presence = presence;
    }

    /**
     * Redis (or Mongo) unreachable: 503, and the client shows presence as unknown (system design §failures). The body
     * names no cause.
     */
    @ExceptionHandler(DataAccessException.class)
    ProblemDetail unavailable() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.SERVICE_UNAVAILABLE, "Presence is unavailable right now.");
    }

    @RateLimited("read")
    @GetMapping("/api/v1/conversations/{id}/presence")
    PresenceView presence(@AuthenticationPrincipal Jwt jwt, @PathVariable String id) {
        var me = jwt.getSubject();
        var memberIds = members.membersOf(id);
        if (!memberIds.contains(me)) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        var others = memberIds.stream().filter(userId -> !userId.equals(me)).toList();
        return new PresenceView(presence.statusOf(others).entrySet().stream()
                .map(e -> new MemberPresence(
                        e.getKey(), e.getValue().online(), e.getValue().lastSeenAt()))
                .toList());
    }
}
