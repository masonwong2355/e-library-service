package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

import com.example.elibrary.catalog.api.Items.PageFormat;
import com.example.elibrary.content.local.LocalContentStorage;
import com.example.elibrary.shared.ApiException;

/**
 * The page images shipped in the repository, and the references the migrations write, must agree on a fresh installation.
 * This reads the real sample-content folder (not a temporary one), through the same storage the application uses. The
 * expected page counts are written out here on purpose: they are what the generator script produces, and they are
 * repeated in V6__page_content.sql, so a change to any one of the three shows up here.
 */
class SampleContentTest extends IntegrationTest {

    private static final Path SAMPLE = Path.of("../sample-content").toAbsolutePath().normalize();
    private static final List<Integer> BOOK_PAGES = List.of(7, 8, 6, 8, 7, 6, 5, 7);

    private final LocalContentStorage storage = new LocalContentStorage(SAMPLE.toString());

    /** The pages of a sample journal's article: 2, 3 or 4, depending on the journal and the article's position. */
    private static int articlePages(int journal, int position) {
        return 2 + ((journal + position) % 3);
    }

    private static String bookId(int n) {
        return "10000000-0000-4000-8000-%012d".formatted(n);
    }

    private static String journalId(int n) {
        return "20000000-0000-4000-8000-%012d".formatted(n);
    }

    @Test
    void everySampleBookHasTheExpectedNumberOfPagesInTheDatabaseAndOnDisk() {
        for (int n = 1; n <= BOOK_PAGES.size(); n++) {
            var row = jdbc.queryForMap("select object_prefix, total_pages, page_format from book where item_id = ?::uuid", bookId(n));
            int expected = BOOK_PAGES.get(n - 1);

            assertThat(row.get("object_prefix")).isEqualTo("books/" + bookId(n) + "/v1");
            assertThat(row.get("total_pages")).isEqualTo(expected);
            assertThat(row.get("page_format")).isEqualTo("WEBP");
            assertThat(expected).as("a sample book has 5 to 8 pages").isBetween(5, 8);
            assertPagesExist((String) row.get("object_prefix"), expected);
        }
    }

    @Test
    void everySampleArticleHasTheExpectedNumberOfPagesInTheDatabaseAndOnDisk() {
        for (int journal = 1; journal <= 6; journal++) {
            var rows = jdbc.queryForList("select object_prefix, total_pages, page_format from article "
                    + "where journal_id = ?::uuid order by start_page", journalId(journal));
            assertThat(rows).hasSize(3);
            for (int position = 1; position <= 3; position++) {
                var row = rows.get(position - 1);
                int expected = articlePages(journal, position);

                assertThat(row.get("object_prefix")).isEqualTo("journals/" + journalId(journal) + "/articles/" + position + "/v1");
                assertThat(row.get("total_pages")).isEqualTo(expected);
                assertThat(row.get("page_format")).isEqualTo("WEBP");
                assertThat(expected).as("a sample article has 2 to 4 pages").isBetween(2, 4);
                assertPagesExist((String) row.get("object_prefix"), expected);
            }
        }
    }

    /** No extra page, no stray file, and in particular no complete document: only the pages the database points at. */
    @Test
    void theSampleFolderHoldsExactlyThePagesTheDatabasePointsAt() throws IOException {
        Set<String> expected = new HashSet<>();
        for (int n = 1; n <= BOOK_PAGES.size(); n++) {
            pagesOf("books/" + bookId(n) + "/v1", BOOK_PAGES.get(n - 1)).forEach(expected::add);
        }
        for (int journal = 1; journal <= 6; journal++) {
            for (int position = 1; position <= 3; position++) {
                pagesOf("journals/" + journalId(journal) + "/articles/" + position + "/v1", articlePages(journal, position))
                        .forEach(expected::add);
            }
        }
        Set<String> onDisk;
        try (var files = Files.walk(SAMPLE)) {
            // Hidden files are the operating system's (.DS_Store), not content.
            onDisk = files.filter(Files::isRegularFile).filter(file -> !file.getFileName().toString().startsWith("."))
                    .map(file -> SAMPLE.relativize(file).toString().replace('\\', '/'))
                    .collect(Collectors.toSet());
        }

        assertThat(onDisk).isEqualTo(expected);
        assertThat(onDisk).allMatch(file -> file.matches(".*/page-\\d{4}\\.webp"));
    }

    @Test
    void everySamplePrefixIsAPlainRelativePathWithNoHostOrUrl() {
        List<String> prefixes = jdbc.queryForList("select object_prefix from book where item_id::text like '10000000-0000-4000-8000-%' "
                + "union all select object_prefix from article where journal_id::text like '20000000-0000-4000-8000-%'", String.class);

        assertThat(prefixes).hasSize(8 + 18).allSatisfy(prefix -> assertThat(prefix)
                .doesNotStartWith("/").doesNotContain("..").doesNotContain(":").doesNotContain("\\")
                .doesNotContain("localhost").doesNotContain("http").doesNotContain(SAMPLE.toString()).endsWith("/v1"));
    }

    private void assertPagesExist(String prefix, int pages) {
        for (String key : pagesOf(prefix, pages)) {
            assertThat(storage.loadPage(key).exists()).as(key).isTrue();
        }
        // ... and there is no page after the last.
        assertThatThrownBy(() -> storage.loadPage(IntegrationTest.pageKey(prefix, pages + 1, PageFormat.WEBP)))
                .isInstanceOf(ApiException.class);
    }

    private static List<String> pagesOf(String prefix, int pages) {
        return IntStream.rangeClosed(1, pages).mapToObj(page -> IntegrationTest.pageKey(prefix, page, PageFormat.WEBP)).toList();
    }
}
