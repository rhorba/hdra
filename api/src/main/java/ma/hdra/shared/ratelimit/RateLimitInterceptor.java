package ma.hdra.shared.ratelimit;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.LinkedHashMap;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import tools.jackson.databind.json.JsonMapper;

/**
 * Story 4.3: takes one request from the caller's allowance for the handler's {@link RateLimited} scope, and answers 429
 * with {@code Retry-After} and a problem body when it is spent. The user is the token's subject, as controllers read it,
 * never anything the request says. No token (Security has already answered 401) or no annotation: the request passes.
 * The body names neither the user nor the scope; nothing is logged.
 */
class RateLimitInterceptor implements HandlerInterceptor {

    static final String TITLE = "Too Many Requests";

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final RateLimiter limiter;

    RateLimitInterceptor(RateLimiter limiter) {
        this.limiter = limiter;
    }

    /** The handler's scope, from the method or else its controller; {@code null} when it has none. */
    static String scopeOf(HandlerMethod handler) {
        var on = AnnotatedElementUtils.findMergedAnnotation(handler.getMethod(), RateLimited.class);
        if (on == null) {
            on = AnnotatedElementUtils.findMergedAnnotation(handler.getBeanType(), RateLimited.class);
        }
        return on == null ? null : on.value();
    }

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler)
            throws IOException {
        if (!(handler instanceof HandlerMethod method)) {
            return true;
        }
        var scope = scopeOf(method);
        var userId = scope == null ? null : callerId();
        if (userId == null) {
            return true;
        }
        var decision = limiter.tryAcquire(scope, userId);
        if (decision.allowed()) {
            return true;
        }
        reject(request, response, decision.retryAfterSeconds());
        return false;
    }

    /** The JWT subject of the authenticated caller, as {@code @AuthenticationPrincipal Jwt} gives it to controllers. */
    private static String callerId() {
        var authentication =
                SecurityContextHolder.getContextHolderStrategy().getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return jwt.getSubject();
        }
        return null;
    }

    /**
     * RFC 9457 body shaped as the app's other problems: type, title, status, detail, instance. Written by hand because
     * the handler never runs; keep it in step with how {@code ProblemDetail} is rendered elsewhere.
     */
    private static void reject(HttpServletRequest request, HttpServletResponse response, long retryAfterSeconds)
            throws IOException {
        var problem = new LinkedHashMap<String, Object>();
        problem.put("type", "about:blank");
        problem.put("title", TITLE);
        problem.put("status", HttpStatus.TOO_MANY_REQUESTS.value());
        problem.put("detail", "Too many requests. Try again in " + retryAfterSeconds + " s.");
        problem.put("instance", request.getRequestURI());
        response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
        response.setHeader(HttpHeaders.RETRY_AFTER, Long.toString(retryAfterSeconds));
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        response.getOutputStream().write(JSON.writeValueAsBytes(problem));
    }
}
