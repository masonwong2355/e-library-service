package com.example.elibrary.catalog;

import static com.example.elibrary.shared.ErrorCode.BOOK_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.ARTICLE_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.CONTENT_UNAVAILABLE;
import static com.example.elibrary.shared.ErrorCode.JOURNAL_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.PAGE_NOT_FOUND;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.elibrary.catalog.api.Books.BookDetails;
import com.example.elibrary.catalog.api.Books.BookSummary;
import com.example.elibrary.catalog.api.Items.PageFormat;
import com.example.elibrary.catalog.api.Items.PageRef;
import com.example.elibrary.catalog.api.Items.ReadableArticle;
import com.example.elibrary.catalog.api.Items.ReadableBook;
import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.catalog.api.Items.ItemLabel;
import com.example.elibrary.catalog.api.Journals.ArticleSummary;
import com.example.elibrary.catalog.api.Journals.JournalDetails;
import com.example.elibrary.catalog.api.Journals.JournalSummary;
import com.example.elibrary.catalog.repository.ArticleRepository;
import com.example.elibrary.catalog.repository.BookRepository;
import com.example.elibrary.catalog.repository.JournalRepository;
import com.example.elibrary.catalog.repository.CatalogItemRepository;
import com.example.elibrary.shared.ApiException;

/**
 * The module's front door. It knows what exists, and where each item's pages are, and says nothing about who may
 * borrow or read it, so everything here is read-only. It never opens a file: that is the content storage's job.
 */
@Service
@Transactional(readOnly = true)
public class CatalogService {

    private final BookRepository books;
    private final JournalRepository journals;
    private final ArticleRepository articles;
    private final CatalogItemRepository items;

    private final Cache pageLocations;

    CatalogService(BookRepository books, JournalRepository journals, ArticleRepository articles,
            CatalogItemRepository items, CacheManager caches) {
        this.pageLocations = caches.getCache("pageLocations");
        this.books = books;
        this.journals = journals;
        this.articles = articles;
        this.items = items;
    }

    /** Shorter than this, a trigram index cannot help, so a plain filter is used. */
    private static final int MIN_INDEXED_SEARCH_LENGTH = 3;

    // ------------------ Book ------------------

    public Page<BookSummary> searchBooks(String query, Pageable page) {
        var rows = query.isEmpty() ? books.browse(ItemKind.BOOK, page)
                : query.length() < MIN_INDEXED_SEARCH_LENGTH ? books.searchShort(containsPattern(query), page)
                : books.search(ItemKind.BOOK, containsPattern(query), page);
        return rows.map(row -> new BookSummary(row.getId(), row.getTitle(), row.getAuthor()));
    }

    public BookDetails book(UUID bookId) {
        return books.findDetailsById(bookId)
                .map(row -> new BookDetails(row.getId(), row.getTitle(), row.getAuthor(), row.getDescription()))
                .orElseThrow(() -> new ApiException(BOOK_NOT_FOUND));
    }

    // ------------------ Journals ------------------
    
    public Page<JournalSummary> searchJournals(String query, Pageable page) {
        var rows = query.isEmpty() ? journals.browse(ItemKind.JOURNAL, page)
                : query.length() < MIN_INDEXED_SEARCH_LENGTH ? journals.searchShort(containsPattern(query), page)
                : journals.search(ItemKind.JOURNAL, containsPattern(query), page);
        return rows.map(row -> new JournalSummary(row.getId(), row.getTitle(), row.getPublisher()));
    }

    /** A journal with its list of articles (titles only, not their text). */
    public JournalDetails journal(UUID journalId) {
        var journal = journals.findDetailsById(journalId).orElseThrow(() -> new ApiException(JOURNAL_NOT_FOUND));
        List<ArticleSummary> contents = articles.findSummariesByJournalIdOrderByStartPage(journalId).stream()
                .map(row -> new ArticleSummary(row.getId(), row.getTitle(), row.getAuthors(), row.getSummary(),
                        row.getStartPage()))
                .toList();
        return new JournalDetails(journal.getId(), journal.getTitle(), journal.getPublisher(),
                journal.getDescription(), contents);
    }

    /** Title and kind of books and journals; ids that are neither are missing from the result. */
    public Map<UUID, ItemLabel> labels(Collection<UUID> itemIds) {
        if (itemIds.isEmpty()) {
            return Map.of();
        }
        return items.findLabels(itemIds).stream().collect(Collectors.toMap(CatalogItemRepository.Label::getId,
                label -> new ItemLabel(label.getItemType(), label.getTitle())));
    }

    /**
     * Title and kind of one item, or null if there is no such book or journal. Cached: an item's kind never changes,
     * and the page endpoints ask for it on every page. Nothing about who may read is cached here.
     */
    @Cacheable(value = "itemLabel", unless = "#result == null")
    public ItemLabel label(UUID itemId) {
        return labels(List.of(itemId)).get(itemId);
    }

    /**
     * What a reader of a book on loan is told: its title, author and number of pages. A book that has no pages yet
     * cannot be read, however valid the loan is.
     */
    public ReadableBook readableBook(UUID bookId) {
        var row = books.findReadingById(bookId).orElseThrow(() -> new ApiException(BOOK_NOT_FOUND));
        if (row.getTotalPages() == null) {
            throw new ApiException(CONTENT_UNAVAILABLE);
        }
        return new ReadableBook(row.getTitle(), row.getAuthor(), row.getTotalPages());
    }

    /** The readable articles of a journal with their page counts, from one query. Articles with no pages are left out. */
    public List<ReadableArticle> readableArticles(UUID journalId) {
        return articles.findReadableByJournalId(journalId).stream()
                .map(row -> new ReadableArticle(row.getId(), row.getTitle(), row.getAuthors(), row.getTotalPages()))
                .toList();
    }

    /**
     * Where one page of a book is. The page number is checked against the book's page count before any path is made,
     * and the path is made only from the trusted prefix, the number and the format. This says nothing about who may
     * read: callers must already have checked that the reader holds an active loan, and the reference must go no
     * further than the content storage.
     */
    public PageRef bookPage(UUID bookId, int pageNumber) {
        PageLocation where = locationOf(List.of("book", bookId), () -> {
            var row = books.findPagesById(bookId).orElseThrow(() -> new ApiException(BOOK_NOT_FOUND));
            return new PageLocation(row.getObjectPrefix(), row.getTotalPages(), row.getPageFormat());
        });
        return pageRef(where.prefix(), where.totalPages(), where.format(), pageNumber);
    }

    /**
     * Where one page of an article is, but only if the article belongs to this journal. An article of another journal
     * is reported as not found, exactly like one that does not exist.
     */
    public PageRef articlePage(UUID journalId, UUID articleId, int pageNumber) {
        PageLocation where = locationOf(List.of("article", journalId, articleId), () -> {
            var row = articles.findPages(articleId, journalId).orElseThrow(() -> new ApiException(ARTICLE_NOT_FOUND));
            return new PageLocation(row.getObjectPrefix(), row.getTotalPages(), row.getPageFormat());
        });
        return pageRef(where.prefix(), where.totalPages(), where.format(), pageNumber);
    }

    /** Where a work's pages are: one entry per book or article, so turning to another page reuses it. */
    private record PageLocation(String prefix, Integer totalPages, PageFormat format) {
    }

    /** Cached, but a missing book or article throws and so is never cached. */
    private PageLocation locationOf(Object key, java.util.function.Supplier<PageLocation> load) {
        try {
            return pageLocations.get(key, load::get);
        } catch (Cache.ValueRetrievalException e) {
            if (e.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw e;
        }
    }

    private static PageRef pageRef(String prefix, Integer totalPages, PageFormat format, int pageNumber) {
        if (prefix == null || totalPages == null || format == null) {
            throw new ApiException(CONTENT_UNAVAILABLE);              // no pages have been prepared for it
        }
        if (pageNumber < 1 || pageNumber > totalPages) {
            throw new ApiException(PAGE_NOT_FOUND);
        }
        // page-0003.webp: the number is zero-padded to four digits, and the extension comes from the format.
        return new PageRef("%s/page-%04d.%s".formatted(prefix, pageNumber, format.extension()), format.mediaType());
    }

    /** A lower-cased LIKE pattern in which the user's own % and _ are plain characters. */
    private static String containsPattern(String query) {
        String literal = query.toLowerCase(Locale.ROOT)
                .replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return "%" + literal + "%";
    }
}
