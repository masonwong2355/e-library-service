package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;
import com.example.elibrary.lending.repository.LoanRepository;

/** A loan must make sense in time, and the database refuses one that does not. */
class LoanConstraintsTest extends IntegrationTest {

    @Autowired
    LoanService loans;
    @Autowired
    LoanRepository loanRepository;
    @Autowired
    TransactionTemplate transaction;

    @Test
    void aLoanMustBeDueAfterItWasBorrowed() {
        UUID user = user();
        UUID book = bookWithLicences(1);

        assertRejected(user, book, "now()", "now() - interval '1 day'", "null");
        assertRejected(user, book, "now()", "now()", "null");
        // An accepted one. It is already returned, so it holds no licence and leaves the counters consistent.
        insert(user, book, "now() - interval '3 days'", "now() + interval '11 days'", "now() - interval '1 day'");
    }

    @Test
    void aLoanCannotBeReturnedBeforeItWasBorrowed() {
        UUID user = user();
        UUID book = bookWithLicences(2);

        assertRejected(user, book, "now()", "now() + interval '14 days'", "now() - interval '1 day'");
        insert(user, book, "now() - interval '3 days'", "now() + interval '11 days'", "now() - interval '1 day'");
    }

    /** Two servers' clocks can differ a little. Closing a loan must never record a return before its borrow. */
    @Test
    void closingWithAClockBehindTheBorrowTimeStillSatisfiesTheRule() {
        UUID book = bookWithLicences(1);
        UUID loanId = loans.borrow(new User(UUID.randomUUID().toString(), null), book, null).id();
        OffsetDateTime borrowedAt = jdbc.queryForObject("select borrowed_at from loan where id = ?",
                OffsetDateTime.class, loanId);

        transaction.executeWithoutResult(status ->
                assertThat(loanRepository.close(loanId, borrowedAt.minusSeconds(60).toInstant())).isOne());

        OffsetDateTime returnedAt = jdbc.queryForObject("select returned_at from loan where id = ?",
                OffsetDateTime.class, loanId);
        assertThat(returnedAt).isEqualTo(borrowedAt);
        // The repository call above closes the loan only; give the licence back so the shared database stays consistent.
        jdbc.update("update licence set available_licences = available_licences + 1 where item_id = ?", book);
    }

    private UUID user() {
        return jdbc.queryForObject("insert into users (subject) values (?) returning user_uuid", UUID.class,
                UUID.randomUUID().toString());
    }

    private void insert(UUID user, UUID item, String borrowedAt, String dueAt, String returnedAt) {
        jdbc.update("insert into loan (id, user_uuid, item_id, borrowed_at, due_at, returned_at) values (?, ?, ?, "
                + borrowedAt + ", " + dueAt + ", " + returnedAt + ")", UUID.randomUUID(), user, item);
    }

    private void assertRejected(UUID user, UUID item, String borrowedAt, String dueAt, String returnedAt) {
        assertThatThrownBy(() -> insert(user, item, borrowedAt, dueAt, returnedAt))
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
