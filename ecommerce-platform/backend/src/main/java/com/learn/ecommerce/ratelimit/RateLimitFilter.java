package com.learn.ecommerce.ratelimit;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Applies rate limiting per client. Wired into the SecurityFilterChain AFTER
 * the JWT filter so the SecurityContext is already populated and we can tell
 * authenticated from anonymous callers to pick the right bucket.
 *
 * Client key:
 *   - authenticated → the username (so the limit follows the user across IPs)
 *   - anonymous     → the client IP (best-effort; behind a proxy you'd use the
 *                     X-Forwarded-For header, configured in Phase 6 ingress)
 *
 * Over-limit → 429 Too Many Requests, the correct status for rate limiting.
 *
 * Not a @Component on purpose — registered explicitly in SecurityConfig so Boot
 * doesn't also auto-register it as a standalone servlet filter.
 */
@RequiredArgsConstructor
public class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiterService rateLimiter;

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean authenticated = auth != null && auth.isAuthenticated()
                && !"anonymousUser".equals(auth.getPrincipal());

        String clientKey = authenticated
                ? "rl:user:" + auth.getName()
                : "rl:ip:" + clientIp(request);

        if (rateLimiter.tryConsume(clientKey, authenticated)) {
            filterChain.doFilter(request, response);
        } else {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setContentType("application/json");
            response.getWriter().write(
                    "{\"status\":429,\"error\":\"Too Many Requests\"," +
                    "\"message\":\"Rate limit exceeded. Slow down.\"}");
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // Don't rate-limit health/metrics; Phase 5 scrapers hit these often.
        String path = request.getRequestURI();
        return path.startsWith("/actuator");
    }

    private String clientIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
