package com.example.elibrary.lending;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Returns overdue loans, and drops idempotency keys past their retention. Safe to run on several instances at once,
 * because closing a loan is an atomic update that only one of them can win.
 *
 * <p>A run walks the overdue loans oldest first in pages (keyset paging), so a loan that fails is passed over for
 * this run and tried again in the next, without holding up the ones behind it. A run is capped, so one run cannot go
 * on for ever; what is left is picked up by the next one.
 */
@Component
public class OverdueLoanJob {

    static final int BATCH_SIZE = 500;
    static final int MAX_BATCHES_PER_RUN = 20;

    private static final Logger log = LoggerFactory.getLogger(OverdueLoanJob.class);

    /**
     * What a run did. {@code closed} counts only loans this run closed; {@code skipped} are loans someone else closed
     * first (the user returned it, or another instance got there), which is normal and needs no action; {@code failed}
     * threw. {@code moreRemain} is true when it stopped at the cap while full pages were still coming.
     */
    public record Result(int closed, int skipped, int failed, boolean moreRemain) {
    }

    private final LoanService loans;

    OverdueLoanJob(LoanService loans) {
        this.loans = loans;
    }

    @Scheduled(fixedDelayString = "${elibrary.overdue-check-interval:PT1M}")
    public void returnOverdueLoans() {
        Result result = run(BATCH_SIZE, MAX_BATCHES_PER_RUN);
        if (result.closed() + result.skipped() + result.failed() > 0) {
            var event = result.failed() > 0 || result.moreRemain() ? log.atWarn() : log.atInfo();
            event.addKeyValue("closed", result.closed()).addKeyValue("skipped", result.skipped())
                    .addKeyValue("failed", result.failed())
                    .addKeyValue("moreRemain", result.moreRemain()).log("Overdue loan run finished");
        }
    }

    /** One run, with the page size and the cap given, so tests can use small numbers. */
    public Result run(int batchSize, int maxBatches) {
        // Housekeeping, not the job's purpose: if it fails, the overdue loans are still returned.
        try {
            loans.purgeIdempotencyKeys();
        } catch (RuntimeException e) {
            log.atError().setCause(e).log("Could not purge expired idempotency keys");
        }
        int closed = 0;
        int skipped = 0;
        int failed = 0;
        boolean moreRemain = false;
        LoanService.OverdueRef after = null;
        for (int batch = 1; batch <= maxBatches; batch++) {
            var page = loans.overdueBatch(after, batchSize);
            for (var loan : page) {
                // One transaction each, so a single bad loan does not hold up the rest.
                try {
                    if (loans.expire(loan.id())) {
                        closed++;
                    } else {
                        skipped++;
                    }
                } catch (RuntimeException e) {
                    failed++;
                    log.atError().addKeyValue("loanId", loan.id()).setCause(e).log("Could not expire loan");
                }
            }
            if (page.size() < batchSize) {
                break;
            }
            after = page.get(page.size() - 1);
            moreRemain = batch == maxBatches;
        }
        return new Result(closed, skipped, failed, moreRemain);
    }
}
