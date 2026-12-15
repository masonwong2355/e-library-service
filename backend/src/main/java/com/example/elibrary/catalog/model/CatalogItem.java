package com.example.elibrary.catalog.model;

import java.util.UUID;

import com.example.elibrary.catalog.api.Items.ItemKind;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * The identity and shared metadata of everything that can be borrowed. A book or a journal shares this id, so an
 * id is unique across both and the database knows which kind it is. Read-only: the application never changes
 * the catalog.
 */
@Entity
@Table(name = "catalog_item")
public class CatalogItem {

    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "item_type")
    private ItemKind itemType;

    private String title;
    private String description;

    protected CatalogItem() {
    }
}
