package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import com.example.elibrary.content.local.LocalContentStorage;

/**
 * The sample files in the repository and the object keys the migrations write must agree on a fresh installation.
 * This reads the real sample-content folder (not a temporary one), through the same storage the application uses.
 */
class SampleContentTest extends IntegrationTest {

    private static final Path SAMPLE = Path.of("../sample-content").toAbsolutePath().normalize();
    private static final String SEEDED_BOOKS = "10000000-0000-4000-8000-%";
    private static final String SEEDED_JOURNALS = "20000000-0000-4000-8000-%";

    private final LocalContentStorage storage = new LocalContentStorage(SAMPLE.toString());

    @Test
    void everySampleBookAndArticleHasItsFileAndItIsAReadablePdf() {
        List<String> keys = seededKeys();

        assertThat(keys).hasSize(8 + 6 * 3).doesNotContainNull();
        keys.forEach(key -> assertThat(storage.open(key).exists()).as(key).isTrue());
    }

    @Test
    void theSampleFolderHoldsNothingTheDatabaseDoesNotPointAt() throws IOException {
        Set<String> onDisk;
        try (var files = Files.walk(SAMPLE)) {
            onDisk = files.filter(Files::isRegularFile)
                    .map(file -> SAMPLE.relativize(file).toString().replace('\\', '/'))
                    .collect(Collectors.toSet());
        }

        assertThat(onDisk).isEqualTo(new HashSet<>(seededKeys()));
    }

    /** Article ids are made up when a database is created, so the files are named by position instead. */
    @Test
    void articleFilesAreNamedByTheirPositionInTheirJournal() {
        List<String> journals = jdbc.queryForList("select item_id::text from journal where item_id::text like ?",
                String.class, SEEDED_JOURNALS);

        assertThat(journals).hasSize(6);
        for (String journal : journals) {
            assertThat(jdbc.queryForList("select object_key from article where journal_id = ?::uuid order by start_page",
                    String.class, journal))
                    .containsExactly(
                            "journals/" + journal + "/articles/1/v1/content.pdf",
                            "journals/" + journal + "/articles/2/v1/content.pdf",
                            "journals/" + journal + "/articles/3/v1/content.pdf");
        }
    }

    @Test
    void everySampleKeyIsAPlainRelativeKeyWithNoPathHostOrUrl() {
        assertThat(seededKeys()).allSatisfy(key -> assertThat(key)
                .doesNotStartWith("/").doesNotContain("..").doesNotContain(":").doesNotContain("\\")
                .doesNotContain("localhost").doesNotContain("http").doesNotContain(SAMPLE.toString())
                .endsWith("/v1/content.pdf"));
    }

    private List<String> seededKeys() {
        return jdbc.queryForList("select object_key from book where item_id::text like ? "
                + "union all select object_key from article where journal_id::text like ?",
                String.class, SEEDED_BOOKS, SEEDED_JOURNALS);
    }
}
