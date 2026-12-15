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

    /** What a page costs: 3 queries the first time anyone reads a book, then 1 for every page, whoever asks. */
    @Test
    void thePageLocationIsCachedPerBookSoAnotherPageOrReaderReusesIt() throws Exception {
        UUID book = bookWithLicences(3);
        String alice = "alice-" + UUID.randomUUID();
        String bob = "bob-" + UUID.randomUUID();
        UUID aliceLoan = loans.borrow(new User(alice, null), book, null).id();
        UUID bobLoan = loans.borrow(new User(bob, null), book, null).id();

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/loans/{id}/pages/1", aliceLoan).with(user(alice))).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).as("cold: the loan, the item's kind, where the pages are").hasSize(3);

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/loans/{id}/pages/2", aliceLoan).with(user(alice))).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).as("another page of the same book").hasSize(1);

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/loans/{id}/pages/3", bobLoan).with(user(bob))).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).as("another reader, another page").hasSize(1);
    }
}
