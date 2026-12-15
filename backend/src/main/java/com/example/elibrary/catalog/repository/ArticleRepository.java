package com.example.elibrary.catalog.repository;

import com.example.elibrary.catalog.model.Article;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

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

    /** Where an article's file is. The file itself is never read here. */
    interface ContentRow {
        String getObjectKey();

        String getContentType();
    }

    /** Matches only if the article belongs to this journal, so one journal's loan cannot reach another's article. */
    @Query("select a.objectKey as objectKey, a.contentType as contentType from Article a "
            + "where a.id = :articleId and a.journalId = :journalId")
    Optional<ContentRow> findContentRef(UUID articleId, UUID journalId);
}
