package com.example.elibrary.catalog.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.catalog.model.Journal;

public interface JournalRepository extends JpaRepository<Journal, UUID> {

    interface Row {
        UUID getId();

        String getTitle();

        String getPublisher();
    }

    interface DetailsRow extends Row {
        String getDescription();
    }

    /** No search term: journals in title order, read from catalog_item_browse (see BookRepository.browse). */
    @Query(value = """
            select j.id as id, i.title as title, j.publisher as publisher
            from Journal j join j.item i
            where i.itemType = :type
            order by i.title, i.id
            """, countQuery = "select count(j) from Journal j")
    Page<Row> browse(ItemKind type, Pageable page);

    /** Three or more characters: match each table's index first, then join (see BookRepository.search). */
    @Query(value = """
            select j.id as id, i.title as title, j.publisher as publisher
            from Journal j join j.item i
            where j.id in (select t.id from CatalogItem t
                           where t.itemType = :type and lower(t.title) like :pattern escape '\\'
                           union
                           select p.id from Journal p where lower(p.publisher) like :pattern escape '\\')
            order by i.title, i.id
            """, countQuery = """
            select count(j) from Journal j
            where j.id in (select t.id from CatalogItem t
                           where t.itemType = :type and lower(t.title) like :pattern escape '\\'
                           union
                           select p.id from Journal p where lower(p.publisher) like :pattern escape '\\')
            """)
    Page<Row> search(ItemKind type, String pattern, Pageable page);

    /** One or two characters: a plain filter (see BookRepository.searchShort). */
    @Query(value = """
            select j.id as id, i.title as title, j.publisher as publisher
            from Journal j join j.item i
            where lower(i.title) like :pattern escape '\\' or lower(j.publisher) like :pattern escape '\\'
            order by i.title, i.id
            """, countQuery = """
            select count(j) from Journal j join j.item i
            where lower(i.title) like :pattern escape '\\' or lower(j.publisher) like :pattern escape '\\'
            """)
    Page<Row> searchShort(String pattern, Pageable page);

    @Query("""
            select j.id as id, i.title as title, j.publisher as publisher, i.description as description
            from Journal j join j.item i where j.id = :id
            """)
    Optional<DetailsRow> findDetailsById(UUID id);
}
