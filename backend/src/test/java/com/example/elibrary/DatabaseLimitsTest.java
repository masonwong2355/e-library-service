package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The pool's connections carry the timeouts from application.properties, so a stuck query or lock cannot hold one for ever. */
class DatabaseLimitsTest extends IntegrationTest {

    @Test
    void connectionsHaveStatementAndLockTimeouts() {
        assertThat(jdbc.queryForObject("show statement_timeout", String.class)).isEqualTo("5s");
        assertThat(jdbc.queryForObject("show lock_timeout", String.class)).isEqualTo("2s");
    }
}
