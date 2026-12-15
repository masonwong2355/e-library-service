package com.example.elibrary;

import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

/** The exact moment a loan stops granting pages, with the clock held under the test's control. */
class PageAccessTimingTest extends IntegrationTest {

    @MockitoBean
    Clock clock;

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    private final AtomicReference<Instant> now = new AtomicReference<>(Instant.now());

    @BeforeEach
    void runTheClockByHand() {
        when(clock.instant()).thenAnswer(invocation -> now.get());
        when(clock.millis()).thenAnswer(invocation -> now.get().toEpochMilli());
    }

    @Test
    void aLoanGrantsPagesUntilTheExactMomentItIsDue() throws Exception {
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), bookWithLicences(2), null).id();
        Instant due = jdbc.queryForObject("select due_at from loan where id = ?", OffsetDateTime.class, loan).toInstant();

        now.set(due.minusNanos(1_000));                                      // a microsecond before it is due
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/loans/{id}/content", loan).with(user(subject))).andExpect(status().isOk());

        now.set(due);                                                         // exactly when it is due: already over
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
        mvc.perform(get("/api/v1/loans/{id}/content", loan).with(user(subject))).andExpect(status().isConflict());

        now.set(due.plusSeconds(1));
        mvc.perform(get("/api/v1/loans/{id}/pages/2", loan).with(user(subject))).andExpect(status().isConflict());
    }
}
