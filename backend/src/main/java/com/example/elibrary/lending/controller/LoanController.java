package com.example.elibrary.lending.controller;

import java.net.URI;
import java.util.UUID;

import org.springframework.data.web.PagedModel;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.LoanStatus;
import com.example.elibrary.lending.api.Loans.LoanView;
import com.example.elibrary.lending.api.Loans.User;
import com.example.elibrary.shared.ErrorCode;
import com.example.elibrary.shared.Errors;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** The user always comes from the token, never from the request. */
@RestController
@RequestMapping("/api/v1/loans")
@SecurityRequirement(name = "bearer")
class LoanController {

    record BorrowRequest(@NotNull UUID itemId) {
    }

    private final LoanService loans;

    LoanController(LoanService loans) {
        this.loans = loans;
    }

    @Operation(summary = "Borrow a book or a journal for 14 days",
            description = "Send an Idempotency-Key to make retries safe: repeating a successful request with "
                    + "the same key returns the same loan. Keys are scoped to the user and kept for 24 hours.")
    @ApiResponse(responseCode = "201", description = "Loan created, or the original loan on a retry")
    @Errors({ ErrorCode.ITEM_NOT_FOUND, ErrorCode.ALREADY_BORROWED, ErrorCode.LOAN_LIMIT_REACHED,
            ErrorCode.NO_LICENCE_AVAILABLE, ErrorCode.IDEMPOTENCY_KEY_REUSED })
    @PostMapping
    ResponseEntity<LoanView> borrow(@AuthenticationPrincipal Jwt jwt,
            @Parameter(description = "Any unique string up to 64 characters, such as a UUID")
            @RequestHeader(name = "Idempotency-Key", required = false) @Size(min = 1, max = 64) String idempotencyKey,
            @Valid @RequestBody BorrowRequest request) {
        var user = new User(jwt.getSubject(), jwt.getClaimAsString("preferred_username"));
        LoanView loan = loans.borrow(user, request.itemId(), idempotencyKey);
        return ResponseEntity.created(URI.create("/api/v1/loans/" + loan.id())).body(loan);
    }

    @Operation(summary = "List my loans",
            description = "ACTIVE (default) is on loan now, soonest due first. ENDED is returned or expired, "
                    + "newest first. ALL is both, newest first.")
    @GetMapping
    PagedModel<LoanView> list(@AuthenticationPrincipal Jwt jwt,
            @RequestParam(defaultValue = "ACTIVE") LoanStatus status,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return new PagedModel<>(loans.list(jwt.getSubject(), status, page, size));
    }

    @Operation(summary = "Get one of my loans", description = "This is where the Location header of a borrow points.")
    @Errors(ErrorCode.LOAN_NOT_FOUND)
    @GetMapping("/{id}")
    LoanView get(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return loans.get(jwt.getSubject(), id);
    }

    @Operation(summary = "Return a loan")
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE })
    @PostMapping("/{id}/return")
    LoanView returnLoan(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return loans.returnLoan(jwt.getSubject(), id);
    }
}
