package ma.hdra.messaging.adapter.web;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import ma.hdra.messaging.MessageStored;
import ma.hdra.messaging.application.ConversationService;
import ma.hdra.messaging.application.DeleteMessageService;
import ma.hdra.messaging.application.MessageHistoryService;
import ma.hdra.messaging.domain.Conversation;
import ma.hdra.messaging.domain.ConversationType;
import ma.hdra.messaging.domain.Member;
import ma.hdra.messaging.domain.MemberRole;
import ma.hdra.messaging.domain.MessageType;
import ma.hdra.shared.ratelimit.RateLimited;
import ma.hdra.users.UserDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.ValueDeserializer;
import tools.jackson.databind.annotation.JsonDeserialize;

/**
 * System design §REST: {@code POST /conversations}, {@code GET /conversations}, {@code PATCH .../members},
 * {@code PATCH .../members/{userId}} (story 7.1), {@code PATCH /conversations/{id}} (story 5.2: settings), {@code GET .../messages}, {@code DELETE .../messages/{seq}}.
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

    /** Story 7.1: ADMIN is the only role to give; there is no way back to MEMBER. */
    record ChangeRoleRequest(
            @NotNull @Pattern(regexp = "ADMIN") String role) {}

    /**
     * Story 5.2: the group's settings; {@code summaryEnabled} is the only one, required, and a JSON boolean: a string or
     * number is a 400, not coerced.
     */
    record ChangeSettingsRequest(
            @NotNull @JsonDeserialize(using = StrictBoolean.class)
            Boolean summaryEnabled) {}

    /** Accepts only {@code true} and {@code false}; JSON null stays null (so {@code @NotNull} answers it). */
    static final class StrictBoolean extends ValueDeserializer<Boolean> {

        @Override
        public Boolean deserialize(JsonParser p, DeserializationContext ctxt) {
            return switch (p.currentToken()) {
                case VALUE_TRUE -> Boolean.TRUE;
                case VALUE_FALSE -> Boolean.FALSE;
                default -> (Boolean) ctxt.handleUnexpectedToken(Boolean.class, p);
            };
        }
    }

    /** {@code name} is the directory's display name (story 3.3), or the id for a user it does not know. */
    record MemberView(String userId, MemberRole role, String name) {}

    record ConversationView(
            String id,
            ConversationType type,
            String title,
            List<MemberView> members,
            long lastSeq,
            boolean summaryEnabled,
            Instant updatedAt) {

        static ConversationView of(Conversation c, Map<String, String> names) {
            return new ConversationView(
                    c.id(),
                    c.type(),
                    c.title(),
                    c.members().stream()
                            .map(m -> new MemberView(m.userId(), m.role(), names.getOrDefault(m.userId(), m.userId())))
                            .toList(),
                    c.lastSeq(),
                    c.summaryEnabled(),
                    c.updatedAt());
        }
    }

    /**
     * The history contract (system design §REST), kept apart from the application records. {@code media} (story 4.1)
     * is left out for TEXT, as in the live {@code msg} frame.
     */
    record MessageView(
            long seq,
            String senderId,
            String clientMsgId,
            MessageType type,
            String body,
            boolean unreadable,
            Instant createdAt,
            @JsonInclude(JsonInclude.Include.NON_NULL) MessageStored.Media media,
            @JsonInclude(JsonInclude.Include.NON_NULL) Long targetSeq,
            boolean deleted) {

        static MessageView of(MessageHistoryService.Entry e) {
            return new MessageView(
                    e.seq(),
                    e.senderId(),
                    e.clientMsgId(),
                    e.type(),
                    e.body(),
                    e.unreadable(),
                    e.createdAt(),
                    e.media(),
                    e.targetSeq(),
                    e.deleted());
        }

        /** Plaintext is never logged (database doc §3.4). */
        @Override
        public String toString() {
            return "MessageView[seq=" + seq + ", senderId=" + senderId + ", unreadable=" + unreadable
                    + (targetSeq == null ? "" : ", targetSeq=" + targetSeq) + (deleted ? ", deleted" : "") + "]";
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
    private final DeleteMessageService deletes;
    private final UserDirectory users;

    ConversationController(
            ConversationService service,
            MessageHistoryService history,
            DeleteMessageService deletes,
            UserDirectory users) {
        this.service = service;
        this.history = history;
        this.deletes = deletes;
        this.users = users;
    }

    /** One directory query for every member of every conversation in the response. */
    private List<ConversationView> views(Collection<Conversation> conversations) {
        var ids = conversations.stream()
                .flatMap(c -> c.members().stream())
                .map(Member::userId)
                .toList();
        var names = users.namesOf(ids);
        return conversations.stream().map(c -> ConversationView.of(c, names)).toList();
    }

    private ConversationView view(Conversation conversation) {
        return views(List.of(conversation)).getFirst();
    }

    /** 201 for a new conversation; 200 when the DIRECT conversation already existed. */
    @RateLimited("write")
    @PostMapping
    ResponseEntity<ConversationView> create(
            @AuthenticationPrincipal Jwt jwt, @Valid @RequestBody CreateConversationRequest request) {
        String me = jwt.getSubject();
        if (request.type() == ConversationType.DIRECT) {
            var result = service.startDirect(me, request.peerId());
            return ResponseEntity.status(result.created() ? HttpStatus.CREATED : HttpStatus.OK)
                    .body(view(result.conversation()));
        }
        var group = service.createGroup(me, request.title(), request.memberIds());
        return ResponseEntity.status(HttpStatus.CREATED).body(view(group));
    }

    /** ADMINs add/remove members; any member may remove themselves to leave. Returns the updated conversation. */
    @RateLimited("write")
    @PatchMapping("/{id}/members")
    ConversationView changeMembers(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @Valid @RequestBody ChangeMembersRequest request) {
        return view(service.changeMembers(jwt.getSubject(), id, request.add(), request.remove()));
    }

    /**
     * Story 7.1: a group ADMIN makes a member an ADMIN; 200 with the updated conversation, also when they already were.
     * Non-member, unknown or malformed id 404; not an admin 403; a target outside the group 404; a DIRECT conversation
     * 409.
     */
    @RateLimited("write")
    @PatchMapping("/{id}/members/{userId}")
    ConversationView changeRole(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @PathVariable @Pattern(regexp = USER_ID) String userId,
            @Valid @RequestBody ChangeRoleRequest request) {
        return view(service.makeAdmin(jwt.getSubject(), id, userId));
    }

    /**
     * Story 5.2: a group ADMIN turns the AI summary on or off; 200 with the updated conversation, also when nothing
     * changed. Non-member, unknown or malformed id 404; not an admin 403; a DIRECT conversation 409.
     */
    @RateLimited("write")
    @PatchMapping("/{id}")
    ConversationView changeSettings(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @Valid @RequestBody ChangeSettingsRequest request) {
        return view(service.setSummaryEnabled(jwt.getSubject(), id, request.summaryEnabled()));
    }

    /** Story 1.5: newest first, only what was sent after the caller joined; non-member 404. */
    @RateLimited("read")
    @GetMapping("/{id}/messages")
    MessagePageView messages(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String id,
            @RequestParam(required = false) @Min(1) Long beforeSeq,
            @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return MessagePageView.of(history.page(jwt.getSubject(), id, beforeSeq, limit));
    }

    /**
     * Story 4.4: the sender deletes their message for everyone, within an hour; 204 also when it was already deleted.
     * Non-member, unknown or malformed id, or no message with that seq 404; not the sender 403; too old, or not a TEXT
     * or IMAGE message, 409.
     */
    @RateLimited("write")
    @DeleteMapping("/{id}/messages/{seq}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void deleteMessage(@AuthenticationPrincipal Jwt jwt, @PathVariable String id, @PathVariable long seq) {
        deletes.deleteForEveryone(jwt.getSubject(), id, seq);
    }

    @RateLimited("read")
    @GetMapping
    List<ConversationView> list(
            @AuthenticationPrincipal Jwt jwt, @RequestParam(defaultValue = "50") @Min(1) @Max(100) int limit) {
        return views(service.listFor(jwt.getSubject(), limit));
    }
}
