package com.example.elibrary.catalog.controller;

import java.util.UUID;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.web.PagedModel;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.example.elibrary.catalog.CatalogService;
import com.example.elibrary.catalog.api.Journals.JournalDetails;
import com.example.elibrary.catalog.api.Journals.JournalSummary;
import com.example.elibrary.shared.ErrorCode;
import com.example.elibrary.shared.Errors;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/** Each issue of a journal is its own journal, with the issue in the title (e.g. "... - Issue 2"). */
@RestController
@RequestMapping("/api/v1/journals")
class JournalController {

    private final CatalogService catalog;

    JournalController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @Operation(summary = "Browse and search journals",
            description = "q matches title or publisher, ignoring case. Results are sorted by title. "
                    + "For how many licences are free, see /api/v1/availability.")
    @GetMapping
    PagedModel<JournalSummary> search(
            @RequestParam(defaultValue = "") @Size(max = 100) String q,
            @RequestParam(defaultValue = "0") @Min(0) @Max(10_000) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        return new PagedModel<>(catalog.searchJournals(q, PageRequest.of(page, size)));
    }

    @Operation(summary = "Journal details and its list of articles (without their text)")
    @Errors(ErrorCode.JOURNAL_NOT_FOUND)
    @GetMapping("/{id}")
    JournalDetails get(@PathVariable UUID id) {
        return catalog.journal(id);
    }
}
