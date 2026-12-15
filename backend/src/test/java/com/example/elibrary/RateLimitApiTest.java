package com.example.elibrary;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@TestPropertySource(properties = "elibrary.rate-limit.requests-per-minute=3")
class RateLimitApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;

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
