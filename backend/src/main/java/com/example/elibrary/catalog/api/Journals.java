package com.example.elibrary.catalog.api;

import java.util.List;
import java.util.UUID;

/** What the catalog says about a journal and its articles. */
public final class Journals {

    private Journals() {
    }

    public record JournalSummary(UUID id, String title, String publisher) {
    }

    /** What is visible without a loan: titles and abstracts, never the article text. */
    public record ArticleSummary(UUID id, String title, String authors, String summary, int startPage) {
    }

    public record JournalDetails(UUID id, String title, String publisher, String description,
            List<ArticleSummary> articles) {
    }
}
