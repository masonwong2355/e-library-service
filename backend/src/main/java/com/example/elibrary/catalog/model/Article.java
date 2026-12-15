package com.example.elibrary.catalog.model;

import java.util.UUID;

import com.example.elibrary.catalog.api.Items.PageFormat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

@Entity
@Table(name = "article")
public class Article {

    @Id
    private UUID id;

    private UUID journalId;
    private String title;
    private String authors;

    @Column(name = "abstract")
    private String summary;

    /** Where the pages are, relative to the storage root. All three are set together or none are. */
    @Column(name = "object_prefix")
    private String objectPrefix;

    @Column(name = "total_pages")
    private Integer totalPages;

    @Enumerated(EnumType.STRING)
    @Column(name = "page_format")
    private PageFormat pageFormat;

    private int startPage;

    protected Article() {
    }
}
