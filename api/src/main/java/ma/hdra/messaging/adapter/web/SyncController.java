package ma.hdra.messaging.adapter.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Map;
import ma.hdra.messaging.adapter.web.ConversationController.MessageView;
import ma.hdra.messaging.application.SyncService;
import ma.hdra.shared.ratelimit.RateLimited;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Story 3.1, system design §sync: {@code POST /api/v1/sync}, on every (re)connect and whenever a seq gap shows. */
@RestController
class SyncController {

    /** Conversation id → the highest seq the client holds; omitted or empty means "anything new". */
    record SyncRequest(
            @Size(max = SyncService.MAX_CONVERSATIONS)
            Map<@NotNull @Size(max = 64) String, @NotNull @Min(0) Long> cursors) {}

    record MemberCursorView(String userId, Long lastDeliveredSeq, Long lastReadSeq) {}

    record ReadStateView(Long myLastReadSeq, List<MemberCursorView> members) {}

    record ConversationSyncView(
            String conversationId, long lastSeq, List<MessageView> messages, boolean hasMore, ReadStateView readState) {

        static ConversationSyncView of(SyncService.ConversationSync c) {
            return new ConversationSyncView(
                    c.conversationId(),
                    c.lastSeq(),
                    c.messages().stream().map(MessageView::of).toList(),
                    c.hasMore(),
                    new ReadStateView(
                            c.readState().myLastReadSeq(),
                            c.readState().members().stream()
                                    .map(m -> new MemberCursorView(m.userId(), m.lastDeliveredSeq(), m.lastReadSeq()))
                                    .toList()));
        }
    }

    record SyncView(List<ConversationSyncView> conversations, boolean hasMore) {}

    private final SyncService sync;

    SyncController(SyncService sync) {
        this.sync = sync;
    }

    @RateLimited("read")
    @PostMapping("/api/v1/sync")
    SyncView sync(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody SyncRequest request) {
        var result = sync.sync(jwt.getSubject(), request.cursors() == null ? Map.of() : request.cursors());
        return new SyncView(
                result.conversations().stream().map(ConversationSyncView::of).toList(), result.hasMore());
    }
}
