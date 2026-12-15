package com.example.elibrary.shared;

import static java.nio.charset.StandardCharsets.UTF_8;

import java.io.IOException;

import jakarta.servlet.http.HttpServletResponse;

/**
 * Writes a problem detail by hand, for the filters and security handlers that run before Spring MVC and so cannot use
 * its exception handler. The body has the same shape as the handler's. Every value is a constant or a hex id, so
 * nothing needs escaping.
 */
final class ProblemJson {

    private ProblemJson() {
    }

    static void write(HttpServletResponse response, ErrorCode code) throws IOException {
        response.setStatus(code.status().value());
        response.setContentType("application/problem+json");
        response.setCharacterEncoding(UTF_8.name());
        response.getWriter().write("{\"title\":\"%s\",\"status\":%d,\"detail\":\"%s\",\"code\":\"%s\",\"requestId\":\"%s\"}"
                .formatted(code.status().getReasonPhrase(), code.status().value(), code.message(), code.name(),
                        RequestIdFilter.current()));
    }
}
