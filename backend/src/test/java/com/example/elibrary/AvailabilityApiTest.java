package com.example.elibrary;

import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.Collections;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

class AvailabilityApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    @Test
    void showsFreeLicencesForBooksAndJournalsWithoutSigningIn() throws Exception {
        UUID book = bookWithLicences(3);
        UUID journal = journalWithLicences(2);
        mvc.perform(post("/api/v1/loans").with(user("reader-" + book)).contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"" + book + "\"}")).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/availability").param("itemIds", book + "," + journal))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['" + book + "'].totalLicences").value(3))
                .andExpect(jsonPath("$['" + book + "'].availableLicences").value(2))
                .andExpect(jsonPath("$['" + journal + "'].availableLicences").value(2));
    }

    @Test
    void aLicenceHeldByAnExpiredLoanCountsAsFreeBecauseTheNextBorrowerTakesItOver() throws Exception {
        UUID book = bookWithLicences(1);
        makeOverdue(loans.borrow(new User("holder-" + book, null), book, null).id());

        mvc.perform(get("/api/v1/availability").param("itemIds", book.toString()))
                .andExpect(jsonPath("$['" + book + "'].availableLicences").value(1));

        // What it shows is what a borrow does: another user gets it at once, and then it really is taken.
        mvc.perform(post("/api/v1/loans").with(user("next-" + book)).contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"" + book + "\"}")).andExpect(status().isCreated());
        mvc.perform(get("/api/v1/availability").param("itemIds", book.toString()))
                .andExpect(jsonPath("$['" + book + "'].availableLicences").value(0))
                .andExpect(jsonPath("$['" + book + "'].totalLicences").value(1));
    }

    @Test
    void leavesOutIdsThatHaveNoLicences() throws Exception {
        mvc.perform(get("/api/v1/availability").param("itemIds", UUID.randomUUID().toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
    }

    @Test
    void limitsHowManyIdsOneRequestMayAsFor() throws Exception {
        mvc.perform(get("/api/v1/availability")).andExpect(status().isBadRequest());
        String tooMany = String.join(",", Collections.nCopies(51, UUID.randomUUID().toString()));
        mvc.perform(get("/api/v1/availability").param("itemIds", tooMany)).andExpect(status().isBadRequest());
    }
}
