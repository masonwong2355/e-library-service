package com.example.elibrary.lending;

import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * What happened to a loan, announced from inside the transaction and logged only once it has committed. A log line
 * written before the commit could say "borrowed" for a loan that the database then rolled back.
 */
final class LoanEvents {

    record Borrowed(UUID loanId, UUID itemId) {
    }

    record Closed(UUID loanId, UUID itemId) {
    }

    @Component
    static class Log {

        private static final Logger log = LoggerFactory.getLogger(LoanEvents.class);

        // fallbackExecution: an event published outside a transaction is still logged rather than dropped.
        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
        void on(Borrowed event) {
            log.atInfo().addKeyValue("loanId", event.loanId()).addKeyValue("itemId", event.itemId()).log("Item borrowed");
        }

        @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
        void on(Closed event) {
            log.atInfo().addKeyValue("loanId", event.loanId()).addKeyValue("itemId", event.itemId()).log("Loan closed");
        }
    }

    private LoanEvents() {
    }
}
