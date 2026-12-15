package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.OverdueLoanJob;
import com.example.elibrary.lending.api.Loans.User;

/** The reconciliation query in db/reconciliation.sql finds items whose licences no longer match their loans. */
class ReconciliationTest extends IntegrationTest {

    @Autowired
    LoanService loans;
    @Autowired
    OverdueLoanJob overdueLoans;

    @Test
    void licencesMatchOpenLoansAfterBorrowsReturnsAndExpiries() throws Exception {
        UUID book = bookWithLicences(3);
        UUID kept = loans.borrow(user(), book, null).id();
        UUID returned = loans.borrow(user(), book, null).id();
        UUID expired = loans.borrow(user(), book, null).id();
        makeOverdue(expired);
        UUID otherBook = bookWithLicences(1);
        UUID overdueElsewhere = loans.borrow(user(), otherBook, null).id();
        makeOverdue(overdueElsewhere);

        loans.borrow(user(), otherBook, null);   // takes over the expired loan's licence
        overdueLoans.returnOverdueLoans();
        loans.returnLoan(subjectOf(returned), returned);

        assertThat(reconciliation()).isEmpty();
        assertThat(kept).isNotNull();
    }

    @Test
    void theQueryReportsAnItemWhoseCounterHasDrifted() throws Exception {
        UUID book = bookWithLicences(5);
        loans.borrow(user(), book, null);
        try {
            jdbc.update("update licence set available_licences = available_licences + 1 where item_id = ?", book);

            assertThat(reconciliation()).singleElement()
                    .satisfies(row -> assertThat(row.get("item_id").toString()).isEqualTo(book.toString()));
        } finally {
            jdbc.update("update licence set available_licences = available_licences - 1 where item_id = ?", book);
        }
    }

    private User user() {
        return new User(UUID.randomUUID().toString(), null);
    }

    private String subjectOf(UUID loanId) {
        return jdbc.queryForObject("select u.subject from loan l join users u on u.user_uuid = l.user_uuid "
                + "where l.id = ?", String.class, loanId);
    }
}
