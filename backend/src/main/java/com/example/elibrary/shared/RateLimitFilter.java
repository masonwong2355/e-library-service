package com.example.elibrary.shared;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;
import java.time.Duration;

import org.springframework.http.HttpHeaders;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Limits each signed-in user. Runs after authentication, so the user is known.
 * Anonymous traffic (browsing) is not limited here: it can only be told apart by IP address, and that is
 * the edge's job (Cloudflare rate limiting rules), where the real client address is known.
 */
class RateLimitFilter extends OncePerRequestFilter {

    private final RateLimiter limiter;

    RateLimitFilter(RateLimiter limiter) {
        this.limiter = limiter;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/api/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken)) {
            chain.doFilter(request, response);
            return;
        }
        Duration wait = limiter.tryAcquire(authentication.getName());
        if (wait.isZero()) {
            chain.doFilter(request, response);
            return;
        }
        ErrorCode code = ErrorCode.RATE_LIMITED;
        response.setStatus(code.status().value());
        response.setHeader(HttpHeaders.RETRY_AFTER, String.valueOf((wait.toMillis() + 999) / 1000));
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(UTF_8.name());
        response.getWriter().write("{\"title\":\"%s\",\"status\":%d,\"detail\":\"%s\",\"code\":\"%s\"}".formatted(
                code.status().getReasonPhrase(), code.status().value(), code.message(), code.name()));
    }
}
