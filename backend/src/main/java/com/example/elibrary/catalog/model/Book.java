package com.example.elibrary.catalog.model;

import java.util.UUID;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.MapsId;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;

/**
 * What is specific to a book; the shared metadata is on its {@link CatalogItem}, which has the same id. The book's
 * text is not in the database: {@code objectKey} says which file holds it.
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

    @Column(name = "object_key")
    private String objectKey;

    @Column(name = "content_type")
    private String contentType;

    protected Book() {
    }
}
