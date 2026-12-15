package com.example.elibrary.lending.controller;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.Availability;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Size;

/**
 * LicenceRepository belong to lending, not the catalog, so availability is asked here. Keeping it apart also lets the
 * catalog be cached for a long time while this answer stays fresh.
 */
@RestController
@RequestMapping("/api/v1/availability")
class AvailabilityController {

    private final LoanService loans;

    AvailabilityController(LoanService loans) {
        this.loans = loans;
    }

    @Operation(summary = "How many licences are free",
            description = "Pass the ids of books or journals (up to 50). Ids with no licences are left out. A licence held "
                    + "by an expired loan counts as free, because the next borrower takes it over immediately.")
    @GetMapping
    Map<UUID, Availability> availability(@RequestParam @Size(min = 1, max = 50) List<UUID> itemIds) {
        return loans.availability(itemIds);
    }
}
