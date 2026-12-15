package com.example.elibrary;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.util.StreamUtils;

import com.example.elibrary.catalog.api.Items.PageFormat;
import com.example.elibrary.lending.LoanService;

// The scheduled overdue job is pushed far into the future, so it cannot close a test's loans behind its back.
// Tests that want the job call it themselves.
@SpringBootTest(properties = "elibrary.overdue-check-interval=P3650D")
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
abstract class IntegrationTest {

    /** A temporary folder that stands in for the content storage root, removed when the test JVM exits. */
    static final Path STORAGE_ROOT = createStorageRoot();

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("elibrary.storage.root", STORAGE_ROOT::toString);
    }

    private static Path createStorageRoot() {
        try {
            Path root = Files.createTempDirectory("elibrary-content-").toRealPath();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> {
                try (var paths = Files.walk(root)) {
                    paths.sorted(Comparator.reverseOrder()).forEach(path -> path.toFile().delete());
                } catch (IOException ignored) {
                    // a leftover temp folder is harmless
                }
            }));
            return root;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    @Autowired
    JdbcTemplate jdbc;

    static RequestPostProcessor user(String id) {
        return jwt().jwt(token -> token.subject(id));
    }

    static RequestPostProcessor user(String id, String username) {
        return jwt().jwt(token -> token.subject(id).claim("preferred_username", username));
    }

    /** A book of its own, so a test never competes with another test for the sample catalogue's licences. */
    UUID bookWithLicences(int licences) {
        return bookTitled("Test", "Test", licences);
    }

    /** A book of three PNG pages: the default, because a PNG can be decoded to prove the image is real. */
    UUID bookTitled(String title, String author, int licences) {
        return bookWithPages(title, author, licences, 3, PageFormat.PNG);
    }

    UUID bookWithPages(String title, String author, int licences, int pages, PageFormat format) {
        UUID id = catalogItem("BOOK", title);
        String prefix = "books/" + id + "/v1";
        jdbc.update("insert into book (item_id, author, object_prefix, total_pages, page_format) values (?, ?, ?, ?, ?)",
                id, author, prefix, pages, format.name());
        writePages(prefix, pages, format, title);
        addLicences(id, licences);
        return id;
    }

    /** A journal of two articles (of 2 and 3 pages), titled "Test Journal, Issue 1". */
    UUID journalWithLicences(int licences) {
        UUID id = catalogItem("JOURNAL", "Test Journal, Issue 1");
        jdbc.update("insert into journal (item_id, publisher) values (?, 'Test')", id);
        for (int position : new int[] { 1, 2 }) {
            String prefix = "journals/" + id + "/articles/" + position + "/v1";
            int pages = position + 1;
            jdbc.update("insert into article (journal_id, title, authors, abstract, object_prefix, total_pages, page_format, start_page) "
                    + "values (?, 'Article ' || ?, 'Test Author', 'Test', ?, ?, 'PNG', ?)", id, position, prefix, pages, position * 10);
            writePages(prefix, pages, PageFormat.PNG, "Article " + position + " of " + id);
        }
        addLicences(id, licences);
        return id;
    }

    /** The ids of a journal's articles, in page order. */
    List<UUID> articleIds(UUID journalId) {
        return jdbc.queryForList("select id from article where journal_id = ? order by start_page", UUID.class, journalId);
    }

    /** The file that holds page n of a book: the storage's key is the trusted prefix, a four-digit page and the format. */
    String pageKeyOfBook(UUID bookId, int page) {
        var row = jdbc.queryForMap("select object_prefix, page_format from book where item_id = ?", bookId);
        return pageKey((String) row.get("object_prefix"), page, PageFormat.valueOf((String) row.get("page_format")));
    }

    String pageKeyOfArticle(UUID articleId, int page) {
        var row = jdbc.queryForMap("select object_prefix, page_format from article where id = ?", articleId);
        return pageKey((String) row.get("object_prefix"), page, PageFormat.valueOf((String) row.get("page_format")));
    }

    static String pageKey(String prefix, int page, PageFormat format) {
        return "%s/page-%04d.%s".formatted(prefix, page, format.extension());
    }

    /** Writes one distinct image per page under the test storage root, which is a temporary folder of its own. */
    void writePages(String prefix, int pages, PageFormat format, String label) {
        for (int page = 1; page <= pages; page++) {
            String text = label + " / page " + page;
            writeFile(pageKey(prefix, page, format), format == PageFormat.PNG ? PageFixtures.png(text) : PageFixtures.webp(text));
        }
    }

    void writeFile(String objectKey, byte[] bytes) {
        try {
            Path file = STORAGE_ROOT.resolve(objectKey);
            Files.createDirectories(file.getParent());
            Files.write(file, bytes);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** The shared identity row. A subtype row (book or journal) must be inserted in the same breath. */
    UUID catalogItem(String type, String title) {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into catalog_item (id, item_type, title, description) values (?, ?, ?, 'Test')",
                id, type, title);
        return id;
    }

    UUID seedBookId(String title) {
        return jdbc.queryForObject("select item_id from book b join catalog_item i on i.id = b.item_id "
                + "where i.title = ?", UUID.class, title);
    }

    /** Items whose licences no longer match their loans (db/reconciliation.sql). Healthy means none. */
    List<Map<String, Object>> reconciliation() {
        return jdbc.queryForList(sqlFile("db/reconciliation.sql"));
    }

    /** Catalog items left without a book or journal row (db/catalog-orphans.sql). Healthy means none. */
    List<Map<String, Object>> itemsWithoutSubtype() {
        return jdbc.queryForList(sqlFile("db/catalog-orphans.sql"));
    }

    private static String sqlFile(String path) {
        try {
            return StreamUtils.copyToString(new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    int openLoans(UUID itemId) {
        return jdbc.queryForObject("select count(*) from loan where item_id = ? and returned_at is null",
                Integer.class, itemId);
    }

    int availableLicences(UUID itemId) {
        return jdbc.queryForObject("select available_licences from licence where item_id = ?", Integer.class, itemId);
    }

    /** Makes a loan overdue by moving its whole life back, so due_at stays after borrowed_at as the database requires. */
    void makeOverdue(UUID loanId) {
        makeOverdueBy(loanId, LoanService.LOAN_PERIOD.plusDays(1));
    }

    void makeOverdueBy(UUID loanId, Duration shift) {
        jdbc.update("update loan set borrowed_at = borrowed_at - make_interval(secs => ?), "
                + "due_at = due_at - make_interval(secs => ?) where id = ?",
                shift.toSeconds(), shift.toSeconds(), loanId);
    }

    void addLicences(UUID itemId, int licences) {
        jdbc.update("insert into licence (item_id, total_licences, available_licences) values (?, ?, ?)",
                itemId, licences, licences);
    }
}
