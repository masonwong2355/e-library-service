package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import com.example.elibrary.lending.model.Loan;

class LoanTest {

    private static final Instant NOW = Instant.parse("2026-12-15T10:00:00Z");

    private static Loan dueAt(Instant due) {
        return new Loan(UUID.randomUUID(), UUID.randomUUID(), due.minus(Duration.ofDays(14)), due);
    }

    @Test
    void aLoanDueExactlyNowIsAlreadyExpired() {
        assertThat(dueAt(NOW).isActiveAt(NOW)).isFalse();
    }

    @Test
    void aLoanIsStillActiveUntilTheLastMomentBeforeItIsDue() {
        assertThat(dueAt(NOW).isActiveAt(NOW.minusNanos(1))).isTrue();
        assertThat(dueAt(NOW.plusNanos(1)).isActiveAt(NOW)).isTrue();
    }
}
