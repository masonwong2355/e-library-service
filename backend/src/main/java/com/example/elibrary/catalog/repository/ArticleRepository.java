package com.example.elibrary.catalog.repository;

import com.example.elibrary.catalog.model.Article;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.example.elibrary.catalog.api.Items.PageFormat;

public interface ArticleRepository extends JpaRepository<Article, UUID> {

    /** An article's metadata, for listing the articles of a journal. It never carries the file reference. */
    interface Row {
        UUID getId();

        String getTitle();

        String getAuthors();

        String getSummary();

        int getStartPage();
    }

    List<Row> findSummariesByJournalIdOrderByStartPage(UUID journalId);

    /** One article of a journal on loan, as the reader is shown it. */
    interface ReadingRow {
        UUID getId();

        String getTitle();

        String getAuthors();

        Integer getTotalPages();
    }

    /** All the readable articles of a journal in one query, so listing them is never one query per article. */
    @Query("""
            select a.id as id, a.title as title, a.authors as authors, a.totalPages as totalPages
            from Article a where a.journalId = :journalId and a.totalPages is not null
            order by a.startPage, a.id
            """)
    List<ReadingRow> findReadableByJournalId(UUID journalId);

    /** Where an article's pages are. Read only when a reader asks for a page. */
    interface PagesRow {
        String getObjectPrefix();

        Integer getTotalPages();

        PageFormat getPageFormat();
    }

    /** Matches only if the article belongs to this journal, so one journal's loan cannot reach another's article. */
    @Query("select a.objectPrefix as objectPrefix, a.totalPages as totalPages, a.pageFormat as pageFormat from Article a "
            + "where a.id = :articleId and a.journalId = :journalId")
    Optional<PagesRow> findPages(UUID articleId, UUID journalId);
}
