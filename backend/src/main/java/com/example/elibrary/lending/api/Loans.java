package com.example.elibrary.lending.api;

import java.time.Instant;
import java.util.UUID;

import com.example.elibrary.catalog.api.Items.ItemKind;

import org.springframework.core.io.Resource;

import io.swagger.v3.oas.annotations.media.Schema;

/** What goes into and comes out of the lending service. */
public final class Loans {

    private Loans() {
    }

    /** The signed-in user as the token describes them: the subject is the token's "sub". The username may be missing. */
    public record User(String subject, String username) {
    }

    /** Which of a user's loans to list. ENDED is returned by the reader, returned by the job, or past due. */
    public enum LoanStatus {
        ACTIVE, ENDED, ALL
    }

    public record LoanView(@Schema(example = "c3e076e1-2f5b-48dd-9ba6-b1ee2b23bc24") UUID id,
            @Schema(example = "10000000-0000-4000-8000-000000000001") UUID itemId, ItemKind kind,
            @Schema(example = "Pride and Prejudice") String itemTitle,
            @Schema(example = "2026-12-15T05:04:13.513980Z") Instant borrowedAt,
            @Schema(example = "2026-12-29T05:04:13.513980Z") Instant dueAt,
            @Schema(description = "Null while the loan is open", example = "null") Instant returnedAt) {
    }

    public record Availability(int totalLicences, int availableLicences) {
    }

    /** A document the reader may read: an open handle to its bytes, which are streamed and never held in memory. */
    public record Document(Resource resource, String contentType, String filename) {
    }
}
