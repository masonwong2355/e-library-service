package com.example.elibrary.catalog.api;

import java.util.UUID;

import io.swagger.v3.oas.annotations.media.Schema;

/** What the catalog says about a book. */
public final class Books {

    private Books() {
    }

    public record BookSummary(
        @Schema(example = "10000000-0000-4000-8000-000000000001") UUID id,
        @Schema(example = "Pride and Prejudice") String title, 
        @Schema(example = "Jane Austen") String author) {
    }

    public record BookDetails(UUID id, String title, String author, String description) {
    }
}
