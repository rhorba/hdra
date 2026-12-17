package ma.hdra.shared.flags;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.SortedSet;
import ma.hdra.shared.ratelimit.RateLimited;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Story 5.1: {@code GET /api/v1/flags} gives a signed-in user the flags on for them; {@code GET /api/v1/admin/flags} and
 * {@code PUT /api/v1/admin/flags/{name}} let a {@code platform-admin} (SecurityConfig guards {@code /api/v1/admin/**}) list
 * and upsert flags. Invalid input is a 400 problem response, with the same limits as M011's validator.
 */
@RestController
class FlagsController {

    /** M011's {@code _id} pattern. */
    static final String NAME = "[a-z0-9][a-z0-9.-]*";

    static final int MAX_NAME = 64;
    static final int MAX_ALLOW_USERS = 1000;
    static final int MAX_USER_ID = 200;

    record EnabledFlagsView(SortedSet<String> flags) {}

    /** {@code null} allow-list means none. */
    record PutFlagRequest(
            @NotNull Boolean enabled,
            @NotNull @Min(0) @Max(100) Integer percent,
            @Size(max = MAX_ALLOW_USERS) List<@NotBlank @Size(max = MAX_USER_ID) String> allowUsers) {}

    record FlagView(String name, boolean enabled, int percent, List<String> allowUsers, Instant updatedAt) {

        static FlagView of(FeatureFlag f) {
            return new FlagView(
                    f.name(),
                    f.enabled(),
                    f.percent(),
                    f.allowUsers().stream().sorted().toList(),
                    f.updatedAt());
        }
    }

    private final FeatureFlags flags;
    private final FlagAdmin admin;

    FlagsController(FeatureFlags flags, FlagAdmin admin) {
        this.flags = flags;
        this.admin = admin;
    }

    @RateLimited("read")
    @GetMapping("/api/v1/flags")
    EnabledFlagsView enabledForMe(@AuthenticationPrincipal Jwt jwt) {
        return new EnabledFlagsView(flags.enabledFor(jwt.getSubject()));
    }

    @RateLimited("read")
    @GetMapping("/api/v1/admin/flags")
    List<FlagView> all() {
        return admin.all().stream().map(FlagView::of).toList();
    }

    @RateLimited("write")
    @PutMapping("/api/v1/admin/flags/{name}")
    FlagView put(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable @Pattern(regexp = NAME) @Size(max = MAX_NAME) String name,
            @Valid @RequestBody PutFlagRequest request) {
        var allowUsers = request.allowUsers() == null ? null : new HashSet<>(request.allowUsers());
        return FlagView.of(admin.save(jwt.getSubject(), name, request.enabled(), request.percent(), allowUsers));
    }
}
