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
import com.example.elibrary.catalog.api.Books.BookDetails;
import com.example.elibrary.catalog.api.Books.BookSummary;
import com.example.elibrary.shared.ErrorCode;
import com.example.elibrary.shared.Errors;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

@RestController
@RequestMapping("/api/v1/books")
class BookController {

    private final CatalogService catalog;

    BookController(CatalogService catalog) {
        this.catalog = catalog;
    }

    @Operation(summary = "Browse and search books",
            description = "q matches title or author, ignoring case. Results are sorted by title. "
                    + "For how many licences are free, see /api/v1/availability.")
    @GetMapping
    PagedModel<BookSummary> search(
            @RequestParam(defaultValue = "") @Size(max = 100) String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int size) {
        // Fixed sort, by title: it is part of the query. A client-chosen sort field is one more input to validate.
        return new PagedModel<>(catalog.searchBooks(q, PageRequest.of(page, size)));
    }

    @Operation(summary = "Book details")
    @Errors(ErrorCode.BOOK_NOT_FOUND)
    @GetMapping("/{id}")
    BookDetails get(@PathVariable UUID id) {
        return catalog.book(id);
    }
}
