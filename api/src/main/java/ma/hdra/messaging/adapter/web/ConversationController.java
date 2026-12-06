package ma.hdra.messaging.adapter.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.MemberRole;
import ma.hdra.messaging.domain.MessageType;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * System design §REST: {@code POST /conversations}, {@code GET /conversations}, {@code PATCH .../members},
 * {@code GET .../messages}.
 */
@RestController
@RequestMapping("/api/v1/conversations")
class ConversationController {

    /** Keycloak subjects are UUIDs; this also keeps {@code '|'} out of directKey. */
    static final String USER_ID = "[A-Za-z0-9_.@-]{1,64}";

    record CreateConversationRequest(
            @NotNull ConversationType type,
            @Pattern(regexp = USER_ID) String peerId,
            String title,
            @Size(max = Conversation.MAX_MEMBERS) List<@NotNull @Pattern(regexp = USER_ID) String> memberIds) {}

    record ChangeMembersRequest(
            @Size(max = Conversation.MAX_MEMBERS) List<@NotNull @Pattern(regexp = USER_ID) String> add,
            @Size(max = Conversation.MAX_MEMBERS) List<@NotNull @Pattern(regexp = USER_ID) String> remove) {}

    record MemberView(String userId, MemberRole role) {}

    record ConversationView(
            String id, ConversationType type, String title, List<MemberView> members, long lastSeq, Instant updatedAt) {

        static ConversationView of(Conversation c) {
            return new ConversationView(
                    c.id(),
                    c.type(),
                    c.title(),
                    c.members().stream()
                            .map(m -> new MemberView(m.userId(), m.role()))
                            .toList(),
                    c.lastSeq(),
                    c.updatedAt());
        }
    }

    /** The history contract (system design §REST), kept apart from the application records. */
    record MessageView(
            long seq,
            String senderId,
            String clientMsgId,
            MessageType type,
            String body,
            boolean unreadable,
            Instant createdAt) {

        static MessageView of(MessageHistoryService.Entry e) {
            return new MessageView(
                    e.seq(), e.senderId(), e.clientMsgId(), e.type(), e.body(), e.unreadable(), e.createdAt());
        }

        /** Plaintext is never logged (database doc §3.4). */
        @Override
        public String toString() {
            return "MessageView[seq=" + seq + ", senderId=" + senderId + ", unreadable=" + unreadable + "]";
        }
    }

    record MessagePageView(List<MessageView> messages, Long nextBeforeSeq) {

        static MessagePageView of(MessageHistoryService.Page page) {
            return new MessagePageView(
                    page.messages().stream().map(MessageView::of).toList(), page.nextBeforeSeq());
        }
    }

    private final ConversationService service;
    private final MessageHistoryService history;

    ConversationController(ConversationService service, MessageHistoryService history) {
        this.service = service;
        this.history = history;
    }

    /** 201 for a new conversation; 200 when the DIRECT conversation already existed. */
    @PostMapping
    ResponseEntity<ConversationView> create(
            @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateConversationRequest request) {
        String me = jwt.getSubject();
        if (request.type() == ConversationType.DIRECT) {
            var result = service.startDirect(me, request.peerId());
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .body(ConversationView.of(result.conversation()));
        }
        var group = service.createGroup(me, request.title(), request.memberIds());
        return ResponseEntity.status(HttpStatus.CREATED).body(ConversationView.of(group));
    }

    /** ADMINs add/remove members; any member may remove themselves to leave. Returns the updated conversation. */
    @PatchMapping("/{id}/members")
    ConversationView changeMembers(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @Valid @RequestBody ChangeMembersRequest request) {
        return ConversationView.of(service.changeMembers(jwt.getSubject(), id, request.add(), request.remove()));
    }

    /** Story 1.5: newest first, only what was sent after the caller joined; non-member 404. */
    @GetMapping("/{id}/messages")
    MessagePageView messages(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestParam(required = false) @Min(1) Long beforeSeq,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return MessagePageView.of(history.page(jwt.getSubject(), id, beforeSeq, limit));
    }

    @GetMapping
    List<ConversationView> list(
            @AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return service.listFor(jwt.getSubject(), limit).stream()
                .map(ConversationView::of)
                .toList();
    }
}
