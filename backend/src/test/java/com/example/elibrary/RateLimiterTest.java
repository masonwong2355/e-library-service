package com.example.elibrary.shared;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

    /** A clock the test can move. */
    private static final class TestClock extends Clock {
        private Instant now = Instant.parse("2026-12-15T00:00:00Z");

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public Instant instant() {
            return now;
        }

        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }
    }

    private final TestClock clock = new TestClock();
    private final RateLimiter limiter = new RateLimiter(2, clock);

    @Test
    void allowsUpToTheLimitThenTellsTheClientHowLongToWait() {
        assertThat(limiter.tryAcquire("a")).isZero();
        assertThat(limiter.tryAcquire("a")).isZero();

        clock.advance(Duration.ofSeconds(20));
        assertThat(limiter.tryAcquire("a")).isEqualTo(Duration.ofSeconds(40));
    }

    @Test
    void startsAFreshWindowAfterAMinute() {
        limiter.tryAcquire("a");
        limiter.tryAcquire("a");
        assertThat(limiter.tryAcquire("a")).isPositive();

        clock.advance(Duration.ofMinutes(1));
        assertThat(limiter.tryAcquire("a")).isZero();
    }

    @Test
    void forgetsClientsWhoseWindowHasEnded() {
        for (int i = 0; i < 100; i++) {
            limiter.tryAcquire("user-" + i);
        }
        assertThat(limiter.size()).isEqualTo(100);

        clock.advance(Duration.ofMinutes(2));
        limiter.tryAcquire("late");

        assertThat(limiter.size()).isEqualTo(1);
    }

    @Test
    void countsEachClientSeparately() {
        limiter.tryAcquire("a");
        limiter.tryAcquire("a");

        assertThat(limiter.tryAcquire("a")).isPositive();
        assertThat(limiter.tryAcquire("b")).isZero();
    }
}
