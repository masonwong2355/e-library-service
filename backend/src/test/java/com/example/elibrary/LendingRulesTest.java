package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.support.TransactionTemplate;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.OverdueLoanJob;
import com.example.elibrary.lending.api.Loans.LoanStatus;
import com.example.elibrary.lending.api.Loans.User;
import com.example.elibrary.lending.repository.LoanRepository;
import com.example.elibrary.shared.ApiException;
import com.example.elibrary.shared.ErrorCode;

/** Concurrency, expiry and failure, driven through the services against a real PostgreSQL. */
class LendingRulesTest extends IntegrationTest {

    @Autowired
    LoanService loans;
    @Autowired
    OverdueLoanJob overdueLoans;
    @Autowired
    LoanRepository loanRepository;
    @Autowired
    TransactionTemplate transaction;

    // ---------------------------------------------------------------- races

    @Test
    void theLastLicenceGoesToExactlyOneUserAndEveryoneElseIsToldWhy() throws Exception {
        UUID book = bookWithLicences(1);

        var outcome = race(IntStream.range(0, 8)
                .<Callable<Object>>mapToObj(i -> () -> loans.borrow(reader(UUID.randomUUID().toString()), book, null))
                .toList());

        assertThat(outcome.successes()).isEqualTo(1);
        assertThat(outcome.failures()).hasSize(7).containsOnly(ErrorCode.NO_LICENCE_AVAILABLE);
        assertThat(availableLicences(book)).isZero();
        assertThat(openLoans(book)).isEqualTo(1);
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void parallelRequestsCannotExceedTheLoanLimitAndTheRestAreToldWhy() throws Exception {
        String userId = UUID.randomUUID().toString();
        List<UUID> books = IntStream.range(0, 10).mapToObj(i -> bookWithLicences(1)).toList();

        var outcome = race(books.stream()
                .<Callable<Object>>map(book -> () -> loans.borrow(reader(userId), book, null))
                .toList());

        assertThat(outcome.successes()).isEqualTo(LoanService.MAX_ACTIVE_LOANS);
        assertThat(outcome.failures()).hasSize(5).containsOnly(ErrorCode.LOAN_LIMIT_REACHED);
        assertThat(books.stream().mapToInt(this::openLoans).sum()).isEqualTo(LoanService.MAX_ACTIVE_LOANS);
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void tenRequestsWithTheSameKeyCreateOneLoan() throws Exception {
        UUID book = bookWithLicences(5);
        String userId = UUID.randomUUID().toString();

        var outcome = race(IntStream.range(0, 10)
                .<Callable<Object>>mapToObj(i -> () -> loans.borrow(reader(userId), book, "same-key"))
                .toList());

        assertThat(outcome.successes()).isEqualTo(10);
        assertThat(outcome.results().stream().map(result -> ((LoanViewId) () -> idOf(result)).id()).distinct())
                .hasSize(1);
        assertThat(openLoans(book)).isEqualTo(1);
        assertThat(availableLicences(book)).isEqualTo(4);
    }

    @Test
    void aReturnAndTheJobClosingTheSameLoanReleaseTheLicenceOnce() throws Exception {
        for (int round = 0; round < 20; round++) {
            UUID book = bookWithLicences(1);
            String userId = UUID.randomUUID().toString();
            UUID loanId = loans.borrow(reader(userId), book, null).id();
            makeOverdue(loanId);

            var outcome = race(List.<Callable<Object>>of(
                    () -> loans.returnLoan(userId, loanId),
                    () -> {
                        overdueLoans.returnOverdueLoans();
                        return null;
                    }));

            // The job never fails; the return fails only when the job got there first. Either way the licence
            // comes back exactly once.
            assertThat(outcome.failures()).allMatch(code -> code == ErrorCode.LOAN_NOT_ACTIVE);
            assertThat(availableLicences(book)).isEqualTo(1);
        }
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void borrowersWithExpiredLoansOnEachOthersItemsDoNotDeadlock() throws Exception {
        for (int round = 0; round < 15; round++) {
            UUID x = bookWithLicences(1);
            UUID y = bookWithLicences(1);
            String alice = UUID.randomUUID().toString();
            String bob = UUID.randomUUID().toString();
            makeOverdue(loans.borrow(reader(alice), x, null).id());
            makeOverdue(loans.borrow(reader(bob), y, null).id());

            var outcome = race(List.<Callable<Object>>of(
                    () -> loans.borrow(reader(alice), y, null),
                    () -> loans.borrow(reader(bob), x, null)));

            assertThat(outcome.successes()).isEqualTo(2);
        }
        assertThat(reconciliation()).isEmpty();
    }

    // ---------------------------------------------------------------- expiry

    @Test
    void anOverdueLoanIsReturnedByTheJobExactlyOnce() {
        UUID book = bookWithLicences(1);
        String userId = UUID.randomUUID().toString();
        makeOverdue(loans.borrow(reader(userId), book, null).id());
        assertThat(loans.list(userId, LoanStatus.ACTIVE, 0, 20)).isEmpty();

        overdueLoans.returnOverdueLoans();
        overdueLoans.returnOverdueLoans();

        assertThat(availableLicences(book)).isEqualTo(1);
    }

    @Test
    void anOverdueItemCanBeBorrowedAgainBeforeTheJobRuns() {
        UUID book = bookWithLicences(1);
        String userId = UUID.randomUUID().toString();
        makeOverdue(loans.borrow(reader(userId), book, null).id());

        assertThat(loans.borrow(reader(userId), book, null).id()).isNotNull();
        assertThat(availableLicences(book)).isZero();
    }

    @Test
    void anotherUserBorrowsAnItemWhoseLoanExpiredWithoutWaitingForTheJob() {
        UUID book = bookWithLicences(1);
        String alice = UUID.randomUUID().toString();
        makeOverdue(loans.borrow(reader(alice), book, null).id());

        assertThat(loans.borrow(reader(UUID.randomUUID().toString()), book, null).id()).isNotNull();

        assertThat(loans.list(alice, LoanStatus.ENDED, 0, 20)).hasSize(1);
        assertThat(availableLicences(book)).isZero();
        overdueLoans.returnOverdueLoans();   // nothing is left for the job to release a second time
        assertThat(availableLicences(book)).isZero();
        assertThat(reconciliation()).isEmpty();
    }

    @Test
    void aLoanDueExactlyNowCountsAsExpiredWhenReclaiming() {
        UUID book = bookWithLicences(1);
        UUID loanId = loans.borrow(reader(UUID.randomUUID().toString()), book, null).id();
        var due = jdbc.queryForObject("select due_at from loan where id = ?", OffsetDateTime.class, loanId).toInstant();

        transaction.executeWithoutResult(status -> {
            assertThat(loanRepository.lockOneOverdue(book, due.minusNanos(1000))).isEmpty();
            assertThat(loanRepository.lockOneOverdue(book, due)).isPresent();
        });
    }

    // ---------------------------------------------------------------- idempotency keys

    @Test
    void aKeyCanBeUsedAgainOnceItHasExpired() {
        UUID first = bookWithLicences(2);
        UUID second = bookWithLicences(2);
        String userId = UUID.randomUUID().toString();
        String key = "expiring-" + userId;
        loans.borrow(reader(userId), first, key);

        assertThatThrownBy(() -> loans.borrow(reader(userId), second, key))
                .isInstanceOfSatisfying(ApiException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));

        jdbc.update("update idempotency_key set created_at = now() - interval '25 hours' where key_value = ?", key);
        overdueLoans.returnOverdueLoans();   // the job also drops keys past their retention

        assertThat(loans.borrow(reader(userId), second, key).itemId()).isEqualTo(second);
    }

    // ---------------------------------------------------------------- failure

    /** The licence is taken before the loan is saved, so a failed save must give it back. */
    @Test
    void aFailedLoanInsertRollsTheLicenceAndTheKeyBack() {
        UUID book = bookWithLicences(2);
        String userId = UUID.randomUUID().toString();
        jdbc.execute("create or replace function fail_loan_insert() returns trigger language plpgsql "
                + "as $$ begin raise exception 'simulated failure'; end $$");
        jdbc.execute("create trigger fail_loan_insert before insert on loan for each row "
                + "when (new.item_id = '" + book + "') execute function fail_loan_insert()");
        try {
            assertThatThrownBy(() -> loans.borrow(reader(userId), book, "rollback-key"))
                    .isInstanceOf(RuntimeException.class).isNotInstanceOf(ApiException.class);
        } finally {
            jdbc.execute("drop trigger fail_loan_insert on loan");
            jdbc.execute("drop function fail_loan_insert()");
        }

        assertThat(availableLicences(book)).isEqualTo(2);
        assertThat(openLoans(book)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from idempotency_key where key_value = 'rollback-key'",
                Integer.class)).isZero();
        assertThat(reconciliation()).isEmpty();
    }

    // ---------------------------------------------------------------- helpers

    private static User reader(String userId) {
        return new User(userId, null);
    }

    private interface LoanViewId {
        Object id();
    }

    private static Object idOf(Object loanView) {
        return ((com.example.elibrary.lending.api.Loans.LoanView) loanView).id();
    }

    private record Outcome(long successes, List<ErrorCode> failures, List<Object> results) {
    }

    /**
     * Starts every task at the same moment, so they really overlap. A rejected request is an expected outcome
     * and is reported by its error code; any other failure fails the test.
     */
    private static Outcome race(List<Callable<Object>> tasks) throws Exception {
        var ready = new CountDownLatch(tasks.size());
        var go = new CountDownLatch(1);
        try (var pool = Executors.newFixedThreadPool(tasks.size())) {
            List<Future<Object>> futures = new ArrayList<>();
            for (var task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    go.await();
                    return task.call();
                }));
            }
            ready.await();
            go.countDown();

            long successes = 0;
            var failures = new ArrayList<ErrorCode>();
            var results = new ArrayList<Object>();
            for (var future : futures) {
                try {
                    results.add(future.get());
                    successes++;
                } catch (ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(ApiException.class);
                    failures.add(((ApiException) e.getCause()).code());
                }
            }
            return new Outcome(successes, failures, results);
        }
    }
}
