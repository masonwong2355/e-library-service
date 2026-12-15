package com.example.elibrary.catalog.repository;

import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.catalog.model.Book;

/**
 * Lists and details select only the columns they show (projections). The reference to a book's file is read on
 * its own, only when a reader with a loan asks for the book. Sorting is part of each query, so callers pass an
 * unsorted page request.
 */
public interface BookRepository extends JpaRepository<Book, UUID> {

    interface Row {
        UUID getId();

        String getTitle();

        String getAuthor();
    }

    interface DetailsRow extends Row {
        String getDescription();
    }

    /**
     * No search term: books in title order. The type condition lets PostgreSQL read catalog_item_browse in order
     * and stop after one page, which a LIKE filter over every row would prevent.
     */
    @Query(value = """
            select b.id as id, i.title as title, b.author as author
            from Book b join b.item i
            where i.itemType = :type
            order by i.title, i.id
            """, countQuery = "select count(b) from Book b")
    Page<Row> browse(ItemKind type, Pageable page);

    /**
     * A search term of three or more characters. Title and author are on different tables, so one OR across them
     * could use neither trigram index. Finding the matching ids on each side first, then joining, can use both.
     */
    @Query(value = """
            select b.id as id, i.title as title, b.author as author
            from Book b join b.item i
            where b.id in (select t.id from CatalogItem t
                           where t.itemType = :type and lower(t.title) like :pattern escape '\\'
                           union
                           select a.id from Book a where lower(a.author) like :pattern escape '\\')
            order by i.title, i.id
            """, countQuery = """
            select count(b) from Book b
            where b.id in (select t.id from CatalogItem t
                           where t.itemType = :type and lower(t.title) like :pattern escape '\\'
                           union
                           select a.id from Book a where lower(a.author) like :pattern escape '\\')
            """)
    Page<Row> search(ItemKind type, String pattern, Pageable page);

    /** One or two characters: a trigram index cannot narrow that, so a plain filter is as good as anything. */
    @Query(value = """
            select b.id as id, i.title as title, b.author as author
            from Book b join b.item i
            where lower(i.title) like :pattern escape '\\' or lower(b.author) like :pattern escape '\\'
            order by i.title, i.id
            """, countQuery = """
            select count(b) from Book b join b.item i
            where lower(i.title) like :pattern escape '\\' or lower(b.author) like :pattern escape '\\'
            """)
    Page<Row> searchShort(String pattern, Pageable page);

    @Query("""
            select b.id as id, i.title as title, b.author as author, i.description as description
            from Book b join b.item i where b.id = :id
            """)
    Optional<DetailsRow> findDetailsById(UUID id);

    /** Where the book's file is. The file itself is never read here. */
    interface ContentRow {
        String getObjectKey();

        String getContentType();
    }

    @Query("select b.objectKey as objectKey, b.contentType as contentType from Book b where b.id = :id")
    Optional<ContentRow> findContentRefById(UUID id);
}
