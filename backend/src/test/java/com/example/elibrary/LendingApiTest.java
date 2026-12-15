package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.jayway.jsonpath.JsonPath;

class LendingApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;

    private final String alice = UUID.randomUUID().toString();

    @Test
    void borrowReadAndReturnABook() throws Exception {
        UUID book = bookTitled("A Tale of Tests", "Tester", 5);
        String loanId = loanIdOf(borrow(alice, book).andExpect(status().isCreated()));

        mvc.perform(get("/api/v1/loans").with(user(alice)))
                .andExpect(jsonPath("$.content[0].itemTitle").value("A Tale of Tests"))
                .andExpect(jsonPath("$.content[0].kind").value("BOOK"));
        // Reading is covered in depth by ContentApiTest; here only that a book on loan can be read, and not after.
        mvc.perform(get("/api/v1/loans/{id}/content", loanId).with(user(alice)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.totalPages").value(3));
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loanId).with(user(alice)))
                .andExpect(status().isOk()).andExpect(content().contentType("image/png"));

        mvc.perform(post("/api/v1/loans/{id}/return", loanId).with(user(alice))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/loans").with(user(alice))).andExpect(jsonPath("$.content.length()").value(0));
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loanId).with(user(alice)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
        mvc.perform(post("/api/v1/loans/{id}/return", loanId).with(user(alice))).andExpect(status().isConflict());
        assertThat(availableLicences(book)).isEqualTo(5);
    }

    @Test
    void theLocationOfABorrowPointsAtTheLoan() throws Exception {
        String location = borrow(alice, bookWithLicences(2)).andExpect(status().isCreated())
                .andReturn().getResponse().getHeader("Location");

        mvc.perform(get(location).with(user(alice))).andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("BOOK"));
        mvc.perform(get(location).with(user("mallory"))).andExpect(status().isNotFound());
    }

    @Test
    void borrowingAJournalNamesItAsAJournal() throws Exception {
        UUID journal = journalWithLicences(2);
        borrow(alice, journal).andExpect(status().isCreated());

        mvc.perform(get("/api/v1/loans").with(user(alice)))
                .andExpect(jsonPath("$.content[0].itemTitle").value("Test Journal, Issue 1"))
                .andExpect(jsonPath("$.content[0].kind").value("JOURNAL"));
    }

    @Test
    void anotherUsersLoanLooksLikeItDoesNotExist() throws Exception {
        String loanId = loanIdOf(borrow(alice, bookWithLicences(2)));

        mvc.perform(get("/api/v1/loans/{id}/content", loanId).with(user("mallory"))).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/loans/{id}/return", loanId).with(user("mallory"))).andExpect(status().isNotFound());
    }

    @Test
    void rejectsBorrowingTheSameItemTwice() throws Exception {
        UUID book = bookWithLicences(2);
        borrow(alice, book).andExpect(status().isCreated());
        borrow(alice, book).andExpect(jsonPath("$.code").value("ALREADY_BORROWED"));
    }

    @Test
    void rejectsASixthLoan() throws Exception {
        for (int i = 0; i < 5; i++) {
            borrow(alice, bookWithLicences(2)).andExpect(status().isCreated());
        }
        borrow(alice, bookWithLicences(2)).andExpect(jsonPath("$.code").value("LOAN_LIMIT_REACHED"));
    }

    @Test
    void rejectsAnItemWithNoFreeLicence() throws Exception {
        UUID book = bookWithLicences(1);
        borrow("first-" + alice, book).andExpect(status().isCreated());
        borrow(alice, book).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NO_LICENCE_AVAILABLE"));
    }

    @Test
    void validatesTheRequestAndRequiresAToken() throws Exception {
        mvc.perform(post("/api/v1/loans").with(user(alice)).contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post("/api/v1/loans").with(user(alice)).contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"not-a-uuid\"}")).andExpect(status().isBadRequest());
        borrow(alice, UUID.randomUUID()).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
        mvc.perform(get("/api/v1/loans")).andExpect(status().isUnauthorized());
    }

    @Test
    void repeatingABorrowWithTheSameKeyReturnsTheSameLoan() throws Exception {
        UUID book = bookWithLicences(5);

        String first = borrow(alice, book, "retry-1").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        String second = borrow(alice, book, "retry-1").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        assertThat(JsonPath.<String>read(second, "$.id")).isEqualTo(JsonPath.<String>read(first, "$.id"));
        assertThat(availableLicences(book)).isEqualTo(4);
    }

    @Test
    void replayingABorrowAfterTheLoanWasReturnedGivesTheOriginalLoanAndTakesNothing() throws Exception {
        UUID book = bookWithLicences(2);
        String loanId = loanIdOf(borrow(alice, book, "replay-after-return"));
        mvc.perform(post("/api/v1/loans/{id}/return", loanId).with(user(alice))).andExpect(status().isOk());

        borrow(alice, book, "replay-after-return").andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(loanId))
                .andExpect(jsonPath("$.returnedAt").isNotEmpty());

        assertThat(availableLicences(book)).isEqualTo(2);
        assertThat(openLoans(book)).isZero();
    }

    @Test
    void aKeyCannotBeReusedForADifferentItem() throws Exception {
        borrow(alice, bookWithLicences(5), "key-a").andExpect(status().isCreated());
        borrow(alice, bookWithLicences(5), "key-a")
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
    }

    @Test
    void storesWhatTheKeyDidWithoutBeingTiedToLoans() throws Exception {
        UUID book = bookWithLicences(5);
        String loanId = loanIdOf(borrow(alice, book, "generic-1"));

        var row = jdbc.queryForMap("select operation, request_hash, resource_id::text as resource_id "
                + "from idempotency_key where key_value = 'generic-1'");
        assertThat(row.get("operation")).isEqualTo("BORROW");
        assertThat(row.get("resource_id")).isEqualTo(loanId);
        assertThat((String) row.get("request_hash")).hasSize(64);
    }

    @Test
    void keysBelongToTheUserWhoSentThem() throws Exception {
        UUID book = bookWithLicences(5);
        borrow(alice, book, "shared-key").andExpect(status().isCreated());
        borrow("bob-" + alice, book, "shared-key").andExpect(status().isCreated());
        assertThat(availableLicences(book)).isEqualTo(3);
    }

    @Test
    void aFailedBorrowIsNotRemembered() throws Exception {
        UUID book = bookWithLicences(1);
        String other = "other-" + alice;
        String otherLoan = loanIdOf(borrow(other, book));

        borrow(alice, book, "after-failure").andExpect(jsonPath("$.code").value("NO_LICENCE_AVAILABLE"));
        mvc.perform(post("/api/v1/loans/{id}/return", otherLoan).with(user(other))).andExpect(status().isOk());

        borrow(alice, book, "after-failure").andExpect(status().isCreated());
    }

    @Test
    void keepsALocalUserRecordWithTheLatestUsername() throws Exception {
        mvc.perform(post("/api/v1/loans").with(user(alice, "alice")).contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"" + bookWithLicences(5) + "\"}")).andExpect(status().isCreated());
        assertThat(usernameOf(alice)).isEqualTo("alice");

        mvc.perform(post("/api/v1/loans").with(user(alice, "alice.renamed")).contentType(APPLICATION_JSON)
                .content("{\"itemId\":\"" + bookWithLicences(5) + "\"}")).andExpect(status().isCreated());
        assertThat(usernameOf(alice)).isEqualTo("alice.renamed");
    }

    /** The database allows an item with no book or journal row; it must still never be lent. */
    @Test
    void anItemWithoutItsBookOrJournalRowCannotBeBorrowed() throws Exception {
        UUID halfCreated = catalogItem("BOOK", "Half created");
        addLicences(halfCreated, 2);
        try {
            borrow(alice, halfCreated).andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("ITEM_NOT_FOUND"));
            assertThat(availableLicences(halfCreated)).isEqualTo(2);
        } finally {
            jdbc.update("delete from licence where item_id = ?", halfCreated);
            jdbc.update("delete from catalog_item where id = ?", halfCreated);
        }
    }

    @Test
    void rejectsAnOversizedKey() throws Exception {
        borrow(alice, bookWithLicences(2), "x".repeat(65)).andExpect(status().isBadRequest());
    }

    @Test
    void listsLoansByStatusInPages() throws Exception {
        String first = loanIdOf(borrow(alice, bookWithLicences(5)));
        borrow(alice, bookWithLicences(5)).andExpect(status().isCreated());
        borrow(alice, bookWithLicences(5)).andExpect(status().isCreated());
        mvc.perform(post("/api/v1/loans/{id}/return", first).with(user(alice))).andExpect(status().isOk());

        mvc.perform(get("/api/v1/loans").with(user(alice))).andExpect(jsonPath("$.page.totalElements").value(2));
        mvc.perform(get("/api/v1/loans").param("status", "ENDED").with(user(alice)))
                .andExpect(jsonPath("$.page.totalElements").value(1))
                .andExpect(jsonPath("$.content[0].id").value(first));
        mvc.perform(get("/api/v1/loans").param("status", "ALL").param("size", "2").with(user(alice)))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.page.totalPages").value(2));
        mvc.perform(get("/api/v1/loans").param("status", "ALL").param("size", "2").param("page", "1")
                .with(user(alice)))
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    void rejectsBadListParameters() throws Exception {
        mvc.perform(get("/api/v1/loans").param("status", "BOGUS").with(user(alice))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/loans").param("size", "0").with(user(alice))).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/loans").param("size", "51").with(user(alice))).andExpect(status().isBadRequest());
    }

    private String usernameOf(String userId) {
        return jdbc.queryForObject("select username from users where subject = ?", String.class, userId);
    }

    private String loanIdOf(ResultActions borrowed) throws Exception {
        return JsonPath.read(borrowed.andReturn().getResponse().getContentAsString(), "$.id");
    }

    private ResultActions borrow(String userId, UUID itemId) throws Exception {
        return borrow(userId, itemId, null);
    }

    private ResultActions borrow(String userId, UUID itemId, String idempotencyKey) throws Exception {
        var request = post("/api/v1/loans").with(user(userId))
                .contentType(APPLICATION_JSON).content("{\"itemId\":\"" + itemId + "\"}");
        if (idempotencyKey != null) {
            request.header("Idempotency-Key", idempotencyKey);
        }
        return mvc.perform(request);
    }
}
