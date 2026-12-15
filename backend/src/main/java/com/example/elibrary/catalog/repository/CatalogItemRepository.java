package com.example.elibrary.catalog.repository;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.catalog.model.CatalogItem;

public interface CatalogItemRepository extends JpaRepository<CatalogItem, UUID> {

    interface Label {
        UUID getId();

        ItemKind getItemType();

        String getTitle();
    }

    /**
     * One query for a mixed list of books and journals, and nothing but the three columns a loan needs. An item
     * that has no book or journal row (a half-created one) is left out, so it cannot be borrowed.
     */
    @Query("""
            select i.id as id, i.itemType as itemType, i.title as title from CatalogItem i
            where i.id in :ids
              and (exists (select 1 from Book b where b.id = i.id) or exists (select 1 from Journal j where j.id = i.id))
            """)
    List<Label> findLabels(Collection<UUID> ids);
}
