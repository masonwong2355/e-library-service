package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.FlywayException;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.util.StreamUtils;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Upgrades a database that is already at version 2 (the schema before catalog_item), the way a running system
 * would be, and checks nothing is lost, and that ambiguous data stops the migration instead of being guessed at.
 * A fresh database is covered by every other test, which all start from an empty one.
 */
class MigrationUpgradeTest {

    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer(DockerImageName.parse("postgres:17-alpine"));

    @BeforeAll
    static void start() {
        POSTGRES.start();
    }

    @AfterAll
    static void stop() {
        POSTGRES.stop();
    }

    @Test
    void anExistingDatabaseKeepsEveryIdLoanLicenceUserAndKey() throws IOException {
        DataSource dataSource = databaseAtVersionTwo();
        var jdbc = new JdbcTemplate(dataSource);
        UUID walden = jdbc.queryForObject("select id from book where title = 'Walden'", UUID.class);
        UUID user = jdbc.queryForObject("insert into users (subject, username) values ('subject-1', 'alice') "
                + "returning user_uuid", UUID.class);
        UUID loan = UUID.randomUUID();
        jdbc.update("insert into loan (id, user_uuid, item_id, borrowed_at, due_at) "
                + "values (?, ?, ?, now(), now() + interval '14 days')", loan, user, walden);
        jdbc.update("update licence set available_licences = available_licences - 1 where item_id = ?", walden);
        jdbc.update("insert into idempotency_key (user_uuid, key_value, operation, request_hash, resource_id) "
                + "values (?, 'key-1', 'BORROW', repeat('a', 64), ?)", user, loan);

        var books = jdbc.queryForList("select id, title, author, description, md5(content) as text from book order by id");
        var journals = jdbc.queryForList("select id, title, publisher, description from journal order by id");
        var articles = jdbc.queryForList("select id, journal_id, title, md5(content) as text from article order by id");
        var loans = jdbc.queryForList("select * from loan order by id");
        var licences = jdbc.queryForList("select * from licence order by item_id");
        var users = jdbc.queryForList("select * from users order by user_uuid");
        var keys = jdbc.queryForList("select * from idempotency_key order by key_value");

        flyway(dataSource, null).migrate();

        assertThat(jdbc.queryForList("select b.item_id as id, i.title, b.author, i.description, md5(b.legacy_content) as text "
                + "from book b join catalog_item i on i.id = b.item_id order by b.item_id")).isEqualTo(books);
        assertThat(jdbc.queryForList("select j.item_id as id, i.title, j.publisher, i.description "
                + "from journal j join catalog_item i on i.id = j.item_id order by j.item_id")).isEqualTo(journals);
        assertThat(jdbc.queryForList("select id, journal_id, title, md5(legacy_content) as text from article order by id"))
                .isEqualTo(articles);
        assertThat(jdbc.queryForList("select * from loan order by id")).isEqualTo(loans);
        assertThat(jdbc.queryForList("select * from licence order by item_id")).isEqualTo(licences);
        assertThat(jdbc.queryForList("select * from users order by user_uuid")).isEqualTo(users);
        assertThat(jdbc.queryForList("select * from idempotency_key order by key_value")).isEqualTo(keys);

        assertThat(jdbc.queryForObject("select count(*) from catalog_item where item_type = 'BOOK'", Integer.class))
                .isEqualTo(books.size());
        assertThat(jdbc.queryForObject("select count(*) from catalog_item where item_type = 'JOURNAL'", Integer.class))
                .isEqualTo(journals.size());
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
                + "where table_name in ('book', 'journal') and column_name in ('title', 'description')", Integer.class))
                .as("the metadata now lives only in catalog_item").isZero();
        assertThat(jdbc.queryForList(sqlFile("db/reconciliation.sql"))).isEmpty();
        assertThat(jdbc.queryForList(sqlFile("db/catalog-orphans.sql"))).isEmpty();
    }

    @Test
    void contentMovesToFileReferencesAndNoTextIsLostOrMisattributed() {
        DataSource dataSource = databaseAt("4");
        var jdbc = new JdbcTemplate(dataSource);
        // A book and an article someone wrote for real: their text is not the sample placeholder.
        UUID customBook = UUID.randomUUID();
        jdbc.update("insert into catalog_item (id, item_type, title, description) values (?, 'BOOK', 'A Custom Book', 'd')",
                customBook);
        jdbc.update("insert into book (item_id, author, content) values (?, 'Me', 'My own text, not a placeholder.')",
                customBook);
        UUID journal = jdbc.queryForObject("select item_id from journal order by item_id limit 1", UUID.class);
        UUID customArticle = UUID.randomUUID();
        // Same start page as the first sample article, so it would shift their positions if positions counted it.
        jdbc.update("insert into article (id, journal_id, title, authors, abstract, content, start_page) "
                + "values (?, ?, 'Custom', 'Me', 'a', 'Custom article text.', 1)", customArticle, journal);
        var bookTexts = jdbc.queryForList("select item_id, md5(content) as text from book order by item_id");
        var articleTexts = jdbc.queryForList("select id, md5(content) as text from article order by id");

        flyway(dataSource, null).migrate();

        // Nothing was lost: every old text is still there, under its new name, untouched.
        assertThat(jdbc.queryForList("select item_id, md5(legacy_content) as text from book order by item_id"))
                .isEqualTo(bookTexts);
        assertThat(jdbc.queryForList("select id, md5(legacy_content) as text from article order by id"))
                .isEqualTo(articleTexts);
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
                + "where table_name in ('book', 'article') and column_name = 'content'", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns where table_name in ('book', 'article') "
                + "and column_name = 'legacy_content' and is_nullable = 'YES'", Integer.class)).isEqualTo(2);

        // The sample catalogue points at the sample files, by the keys the files are stored under.
        assertThat(jdbc.queryForObject("select count(*) from book where object_key = 'books/' || item_id || '/v1/content.pdf' "
                + "and content_type = 'application/pdf'", Integer.class)).isEqualTo(8);
        assertThat(jdbc.queryForList("select object_key from article where journal_id = ? and object_key is not null "
                + "order by start_page", String.class, journal)).containsExactly(
                        "journals/" + journal + "/articles/1/v1/content.pdf",
                        "journals/" + journal + "/articles/2/v1/content.pdf",
                        "journals/" + journal + "/articles/3/v1/content.pdf");

        // The rows someone wrote are not pointed at a sample file by mistake: no key, text kept, and the migration
        // did not fail on them.
        assertThat(jdbc.queryForObject("select object_key is null and content_type is null and legacy_content = "
                + "'My own text, not a placeholder.' from book where item_id = ?", Boolean.class, customBook)).isTrue();
        assertThat(jdbc.queryForObject("select object_key is null and legacy_content = 'Custom article text.' "
                + "from article where id = ?", Boolean.class, customArticle)).isTrue();
    }

    @Test
    void anIdUsedByBothABookAndAJournalStopsTheMigrationAndChangesNothing() {
        DataSource dataSource = databaseAtVersionTwo();
        var jdbc = new JdbcTemplate(dataSource);
        UUID shared = jdbc.queryForObject("select id from book limit 1", UUID.class);
        jdbc.update("insert into journal (id, title, publisher, description) values (?, 'Clash', 'P', 'D')", shared);

        assertThatThrownBy(() -> flyway(dataSource, null).migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("used by both a book and a journal")
                .hasMessageContaining(shared.toString());

        assertUntouched(jdbc);
    }

    @Test
    void aLicenceForNothingStopsTheMigrationAndChangesNothing() {
        DataSource dataSource = databaseAtVersionTwo();
        var jdbc = new JdbcTemplate(dataSource);
        UUID nothing = UUID.randomUUID();
        jdbc.update("insert into licence (item_id, total_licences, available_licences) values (?, 1, 1)", nothing);

        assertThatThrownBy(() -> flyway(dataSource, null).migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("neither a book nor a journal")
                .hasMessageContaining(nothing.toString());

        assertUntouched(jdbc);
    }

    @Test
    void aLoanWithImpossibleTimesStopsTheLoanChecksAndNamesIt() {
        DataSource dataSource = databaseAt("3");
        var jdbc = new JdbcTemplate(dataSource);
        UUID item = jdbc.queryForObject("select item_id from licence limit 1", UUID.class);
        UUID user = jdbc.queryForObject("insert into users (subject) values ('s') returning user_uuid", UUID.class);
        UUID loan = UUID.randomUUID();
        jdbc.update("insert into loan (id, user_uuid, item_id, borrowed_at, due_at) "
                + "values (?, ?, ?, now(), now() - interval '1 day')", loan, user, item);

        assertThatThrownBy(() -> flyway(dataSource, null).migrate())
                .isInstanceOf(FlywayException.class)
                .hasMessageContaining("impossible times")
                .hasMessageContaining(loan.toString());

        assertThat(jdbc.queryForObject("select count(*) from pg_constraint where conname = 'loan_due_after_borrowed'",
                Integer.class)).isZero();
    }

    /** A failed migration rolled back: no catalog_item, and the old tables are as they were. */
    private static void assertUntouched(JdbcTemplate jdbc) {
        assertThat(jdbc.queryForObject("select to_regclass('catalog_item')", String.class)).isNull();
        assertThat(jdbc.queryForObject("select count(*) from information_schema.columns "
                + "where table_name = 'book' and column_name = 'title'", Integer.class)).isOne();
    }

    // ------------------------------------------------ helpers

    private static DataSource databaseAtVersionTwo() {
        return databaseAt("2");
    }

    private static DataSource databaseAt(String version) {
        String name = "upgrade_" + UUID.randomUUID().toString().replace("-", "");
        new JdbcTemplate(new DriverManagerDataSource(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(),
                POSTGRES.getPassword())).execute("create database " + name);
        String url = POSTGRES.getJdbcUrl().replace("/" + POSTGRES.getDatabaseName(), "/" + name);
        DataSource dataSource = new DriverManagerDataSource(url, POSTGRES.getUsername(), POSTGRES.getPassword());
        flyway(dataSource, version).migrate();
        return dataSource;
    }

    private static Flyway flyway(DataSource dataSource, String target) {
        var configuration = Flyway.configure().dataSource(dataSource).locations("classpath:db/migration");
        if (target != null) {
            configuration.target(target);
        }
        return configuration.load();
    }

    private static String sqlFile(String path) throws IOException {
        return StreamUtils.copyToString(new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8);
    }
}
