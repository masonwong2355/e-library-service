package com.example.elibrary;

import org.junit.jupiter.api.Test;
import org.springframework.modulith.core.ApplicationModules;

class ModularityTest {

    /** Fails on a dependency cycle or on one module reaching into another's internal package. */
    @Test
    void modulesRespectTheirBoundaries() {
        ApplicationModules.of(ElibraryApplication.class).verify();
    }
}
