package ma.hdra.shared.ratelimit;

import java.util.List;
import java.util.Set;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** Story 4.3: which {@code /api/**} handlers name no {@link RateLimited} class. */
final class RateLimitedRoutes {

    /** Handlers (as {@code Controller#method}) let through without a class. Keep it empty: every route picks one. */
    static final Set<String> ALLOWED_WITHOUT_CLASS = Set.of();

    private RateLimitedRoutes() {}

    static List<String> unclassified(RequestMappingHandlerMapping mapping) {
        return mapping.getHandlerMethods().entrySet().stream()
                .filter(e -> e.getKey().getPatternValues().stream().anyMatch(p -> p.startsWith("/api/")))
                .map(e -> e.getValue())
                .filter(handler -> RateLimitInterceptor.scopeOf(handler) == null)
                .map(handler -> handler.getBeanType().getSimpleName() + "#"
                        + handler.getMethod().getName())
                .filter(name -> !ALLOWED_WITHOUT_CLASS.contains(name))
                .sorted()
                .toList();
    }
}
