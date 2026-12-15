package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

/** "Item borrowed" is logged only for a borrow that the database kept. */
class LoanEventLogTest extends IntegrationTest {

    @Autowired
    LoanService loans;
    @Autowired
    TransactionTemplate transaction;

    private final ListAppender<ILoggingEvent> appender = new ListAppender<>();
    private final Logger logger = (Logger) LoggerFactory.getLogger("com.example.elibrary.lending.LoanEvents");

    @BeforeEach
    void capture() {
        appender.start();
        logger.addAppender(appender);
    }

    @AfterEach
    void release() {
        logger.detachAppender(appender);
    }

    @Test
    void aCommittedBorrowAndReturnAreLogged() {
        var user = new User("log-" + UUID.randomUUID(), null);
        var loan = loans.borrow(user, bookWithLicences(1), null);
        loans.returnLoan(user.subject(), loan.id());

        assertThat(messages()).containsExactly("Item borrowed", "Loan closed");
    }

    @Test
    void aBorrowThatRollsBackIsNotLogged() {
        var user = new User("log-" + UUID.randomUUID(), null);
        UUID book = bookWithLicences(1);

        transaction.executeWithoutResult(status -> {
            loans.borrow(user, book, null);
            assertThat(messages()).as("nothing is logged before the commit").isEmpty();
            status.setRollbackOnly();
        });

        assertThat(messages()).isEmpty();
        assertThat(openLoans(book)).isZero();
    }

    private List<String> messages() {
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).toList();
    }
}
