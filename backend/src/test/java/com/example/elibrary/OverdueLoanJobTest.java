package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.OverdueLoanJob;
import com.example.elibrary.lending.api.Loans.User;

/** How a run of the job behaves when there are more loans than one page, and when one of them keeps failing. */
class OverdueLoanJobTest extends IntegrationTest {

    @Autowired
    LoanService loans;
    @Autowired
    OverdueLoanJob job;

    /** Start every test with nothing overdue, so the numbers below are only this test's loans. */
    @BeforeEach
    void drain() {
        while (job.run(500, 100).closed() > 0) {
            // keep going until a run finds nothing
        }
    }

    @Test
    void aLoanThatFailsDoesNotStopTheOnesBehindItAndIsTriedAgainNextRun() {
        List<UUID> overdue = overdueLoans(12);      // index 0 is the oldest, so it is the first one visited
        UUID failing = overdue.get(0);
        jdbc.execute("create or replace function fail_loan_close() returns trigger language plpgsql "
                + "as $$ begin raise exception 'simulated failure'; end $$");
        jdbc.execute("create trigger fail_loan_close before update on loan for each row "
                + "when (old.id = '" + failing + "' and new.returned_at is not null) execute function fail_loan_close()");
        OverdueLoanJob.Result firstRun;
        try {
            firstRun = job.run(5, 10);               // pages of 5: the failure is in the first page
        } finally {
            jdbc.execute("drop trigger fail_loan_close on loan");
            jdbc.execute("drop function fail_loan_close()");
        }

        assertThat(firstRun.closed()).isEqualTo(11);
        assertThat(firstRun.failed()).isOne();
        assertThat(firstRun.moreRemain()).isFalse();
        assertThat(overdue.subList(1, 12)).allMatch(this::isClosed);
        assertThat(isClosed(failing)).isFalse();

        assertThat(job.run(5, 10).closed()).isOne();
        assertThat(isClosed(failing)).isTrue();
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void aRunStopsAtItsCapOldestFirstAndTheNextRunContinues() {
        List<UUID> overdue = overdueLoans(12);

        var first = job.run(5, 2);

        assertThat(first.closed()).isEqualTo(10);
        assertThat(first.moreRemain()).isTrue();
        assertThat(overdue.subList(0, 10)).allMatch(this::isClosed);     // the ten oldest
        assertThat(overdue.subList(10, 12)).noneMatch(this::isClosed);

        var second = job.run(5, 2);
        assertThat(second.closed()).isEqualTo(2);
        assertThat(second.moreRemain()).isFalse();
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void aRunWithNothingOverdueDoesNothing() {
        assertThat(job.run(5, 2)).isEqualTo(new OverdueLoanJob.Result(0, 0, 0, false));
    }

    /** n loans on n different books, each overdue by a different amount: the first returned is the oldest. */
    /**
     * A loan that the user (or another instance) closed between the job reading it and closing it is not counted as
     * closed by this run. The trigger makes the job's own update change no row, which is what losing that race looks like.
     */
    @Test
    void aLoanClosedBySomeoneElseFirstIsSkippedNotCounted() {
        UUID raced = overdueLoans(1).get(0);
        jdbc.execute("create or replace function ignore_loan_close() returns trigger language plpgsql "
                + "as $$ begin return null; end $$");
        jdbc.execute("create trigger ignore_loan_close before update on loan for each row "
                + "when (old.id = '" + raced + "' and new.returned_at is not null) execute function ignore_loan_close()");
        OverdueLoanJob.Result raceRun;
        try {
            raceRun = job.run(500, 5);
        } finally {
            jdbc.execute("drop trigger ignore_loan_close on loan");
            jdbc.execute("drop function ignore_loan_close()");
        }

        assertThat(raceRun).isEqualTo(new OverdueLoanJob.Result(0, 1, 0, false));
        assertThat(isClosed(raced)).isFalse();
        assertThat(job.run(500, 5).closed()).isOne();           // with nobody in the way, the next run closes it
        assertThat(isClosed(raced)).isTrue();
    }

    /** Dropping old idempotency keys is housekeeping: if it breaks, the loans that are due must still be returned. */
    @Test
    void aFailureCleaningUpIdempotencyKeysDoesNotStopOverdueLoansBeingReturned() {
        UUID loan = overdueLoans(1).get(0);
        jdbc.execute("create or replace function fail_key_purge() returns trigger language plpgsql "
                + "as $$ begin raise exception 'simulated failure'; end $$");
        jdbc.execute("create trigger fail_key_purge before delete on idempotency_key for each statement "
                + "execute function fail_key_purge()");
        OverdueLoanJob.Result result;
        try {
            result = job.run(500, 5);
        } finally {
            jdbc.execute("drop trigger fail_key_purge on idempotency_key");
            jdbc.execute("drop function fail_key_purge()");
        }

        assertThat(result.closed()).isEqualTo(1);
        assertThat(result.failed()).isZero();
        assertThat(isClosed(loan)).isTrue();
        assertThat(reconciliation()).isEmpty();
    }

    private List<UUID> overdueLoans(int n) {
        var ids = new ArrayList<UUID>();
        for (int i = 0; i < n; i++) {
            UUID book = bookWithLicences(1);
            UUID loan = loans.borrow(new User(UUID.randomUUID().toString(), null), book, null).id();
            makeOverdueBy(loan, LoanService.LOAN_PERIOD.plusDays(1).plus(Duration.ofHours(n - i)));
            ids.add(loan);
        }
        return ids;
    }

    private boolean isClosed(UUID loanId) {
        return jdbc.queryForObject("select returned_at is not null from loan where id = ?", Boolean.class, loanId);
    }
}
