package com.example.elibrary.shared;

import java.io.IOException;
import java.util.UUID;

import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Gives every request an id of its own, so a client that reports "requestId a8c3f172ab12" can be matched to the server
 * log line for it. The id is made here and never taken from the client, so nothing a caller sends ends up in the log.
 * It runs before the security filters, so even a 401 carries one.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
class RequestIdFilter extends OncePerRequestFilter {

    static final String KEY = "requestId";
    static final String HEADER = "X-Request-Id";

    /** The id of the request being handled on this thread, or a new one if there is none (outside a request). */
    static String current() {
        String id = MDC.get(KEY);
        return id != null ? id : newId();
    }

    private static String newId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = newId();
        MDC.put(KEY, id);
        response.setHeader(HEADER, id);
        try {
            chain.doFilter(request, response);
        } finally {
            MDC.remove(KEY);
        }
    }
}
