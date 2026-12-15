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

    UUID bookTitled(String title, String author, int licences) {
        UUID id = catalogItem("BOOK", title);
        String key = "books/" + id + "/v1/content.pdf";
        jdbc.update("insert into book (item_id, author, object_key, content_type) values (?, ?, ?, 'application/pdf')",
                id, author, key);
        writePdf(key, PdfFixtures.pdf("Book: " + title));
        addLicences(id, licences);
        return id;
    }

    /** A journal of two articles, titled "Test Journal, Issue 1", each with a small PDF. */
    UUID journalWithLicences(int licences) {
        UUID id = catalogItem("JOURNAL", "Test Journal, Issue 1");
        jdbc.update("insert into journal (item_id, publisher) values (?, 'Test')", id);
        for (int position : new int[] { 1, 2 }) {
            String key = "journals/" + id + "/articles/" + position + "/v1/content.pdf";
            jdbc.update("insert into article (journal_id, title, authors, abstract, object_key, content_type, start_page) "
                    + "values (?, 'Article ' || ?, 'Test', 'Test', ?, 'application/pdf', ?)",
                    id, position, key, position * 10);
            writePdf(key, PdfFixtures.pdf("Article " + position + " of " + id));
        }
        addLicences(id, licences);
        return id;
    }

    /** The ids of a journal's articles, in page order. */
    List<UUID> articleIds(UUID journalId) {
        return jdbc.queryForList("select id from article where journal_id = ? order by start_page", UUID.class, journalId);
    }

    String objectKeyOfBook(UUID bookId) {
        return jdbc.queryForObject("select object_key from book where item_id = ?", String.class, bookId);
    }

    /** Writes a file under the test storage root, which is a temporary folder of its own. */
    void writePdf(String objectKey, byte[] bytes) {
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
