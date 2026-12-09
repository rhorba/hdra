package ma.hdra.users.adapter.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import ma.hdra.users.UserDirectory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Story 3.0: records every authenticated REST caller before the request is handled, so a user is in the directory
 * from their first call. Registered at the lowest order, after Spring Security has set the authentication.
 */
@Component
class RecordCallerFilter extends OncePerRequestFilter {

    private final UserDirectory directory;

    RecordCallerFilter(UserDirectory directory) {
        this.directory = directory;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if (SecurityContextHolder.getContext().getAuthentication() instanceof JwtAuthenticationToken token) {
            directory.record(token.getToken());
        }
        chain.doFilter(request, response);
    }
}
