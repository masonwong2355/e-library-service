package com.example.elibrary.catalog.model;

import java.util.UUID;

import com.example.elibrary.catalog.api.Items.PageFormat;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

/**
 * What is specific to a book; the shared metadata is on its {@link CatalogItem}, which has the same id. The book's
 * pages are not in the database: {@code objectPrefix}, {@code totalPages} and {@code pageFormat} say where they are.
 */
@Entity
@Table(name = "book")
public class Book {

    @Id
    private UUID id;

    @OneToOne(fetch = FetchType.LAZY, optional = false)
    @MapsId
    @JoinColumn(name = "item_id")
    private CatalogItem item;

    private String author;

    /** Where the pages are, relative to the storage root. All three are set together or none are. */
    @Column(name = "object_prefix")
    private String objectPrefix;

    @Column(name = "total_pages")
    private Integer totalPages;

    @Enumerated(EnumType.STRING)
    @Column(name = "page_format")
    private PageFormat pageFormat;

    protected Book() {
    }
}
