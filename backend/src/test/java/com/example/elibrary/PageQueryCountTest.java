package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

/** Turning a page costs one query, the loan's authorisation. What the catalog says about the page is cached. */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector=com.example.elibrary.SqlRecorder")
class PageQueryCountTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    @Test
    void aWarmPageRequestRunsOneQueryAndAReturnedLoanStillStops() throws Exception {
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), bookWithLicences(2), null).id();
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isOk());   // warms the cache

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).hasSize(1).allMatch(sql -> sql.toLowerCase().contains("from loan"));

        loans.returnLoan(subject, loan);
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
    }
}
