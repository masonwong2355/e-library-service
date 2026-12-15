package com.example.elibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

@TestPropertySource(properties = "elibrary.rate-limit.requests-per-minute=3")
class RateLimitApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    @Test
    void rejectsRequestsOverTheLimitWithRetryAfter() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/books").with(user("limited"))).andExpect(status().isOk());
        }

        mvc.perform(get("/api/v1/books").with(user("limited")))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    /**
     * Reading counts like any other request: three pages and the fourth is refused, with the usual Retry-After. Turning a
     * page is one request, so a reader is nowhere near the real limit (120 a minute) in normal use. Separate limits for
     * content, and watching for unusual page access, would be a production concern; a limit is not copyright protection.
     */
    @Test
    void pageRequestsAreCountedAndLimitedLikeAnyOther() throws Exception {
        String reader = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(reader, null), bookWithLicences(2), null).id();

        for (int page = 1; page <= 3; page++) {
            mvc.perform(get("/api/v1/loans/{id}/pages/{page}", loan, page).with(user(reader))).andExpect(status().isOk());
        }

        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(reader)))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void countsEachUserSeparately() throws Exception {
        for (int i = 0; i < 3; i++) {
            mvc.perform(get("/api/v1/books").with(user("busy"))).andExpect(status().isOk());
        }
        mvc.perform(get("/api/v1/books").with(user("quiet"))).andExpect(status().isOk());
    }

    @Test
    void leavesAnonymousBrowsingAndHealthChecksToTheEdge() throws Exception {
        for (int i = 0; i < 6; i++) {
            mvc.perform(get("/api/v1/books")).andExpect(status().isOk());
            mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        }
    }
}
