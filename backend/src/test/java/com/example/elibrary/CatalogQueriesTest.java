package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.lending.LoanContentService;
import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.LoanStatus;
import com.example.elibrary.lending.api.Loans.User;

/** A book or article can be megabytes of text, so only a reader with a loan may cause it to be read. */
@TestPropertySource(properties = "spring.jpa.properties.hibernate.session_factory.statement_inspector="
        + "com.example.elibrary.SqlRecorder")
class CatalogQueriesTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;
    @Autowired
    LoanContentService loanContent;

    @Test
    void browsingAndDetailsNeverSelectTheText() throws Exception {
        UUID book = seedBookId("Walden");
        SqlRecorder.clear();

        mvc.perform(get("/api/v1/books")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/books/{id}", book)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/journals")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/journals/{id}", "20000000-0000-4000-8000-000000000001")).andExpect(status().isOk());

        // Browsing reads metadata only: never a file reference, and never any of the old text.
        assertThat(SqlRecorder.statements()).isNotEmpty()
                .noneMatch(sql -> sql.toLowerCase().contains("object_prefix"))
                .noneMatch(sql -> sql.toLowerCase().contains("page_format"))
                .noneMatch(sql -> sql.toLowerCase().contains("legacy_"));
    }

    /** The three paths are different queries on purpose; this checks each one is the shape it is meant to be. */
    @Test
    void browsingFiltersByTypeAndSearchUsesTheShapeThatSuitsItsLength() throws Exception {
        SqlRecorder.clear();
        mvc.perform(get("/api/v1/books")).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).anyMatch(sql -> sql.toLowerCase().contains("item_type=")
                || sql.toLowerCase().contains("item_type ="));
        assertThat(SqlRecorder.statements()).noneMatch(sql -> sql.toLowerCase().contains(" like "));

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/books").param("q", "walden")).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).anyMatch(sql -> sql.toLowerCase().contains(" union "));

        SqlRecorder.clear();
        mvc.perform(get("/api/v1/books").param("q", "wa")).andExpect(status().isOk());
        assertThat(SqlRecorder.statements()).anyMatch(sql -> sql.toLowerCase().contains(" like "))
                .noneMatch(sql -> sql.toLowerCase().contains(" union "));
    }

    /** Naming five loans' items is one query on catalog_item, whatever mix of books and journals they are. */
    @Test
    void listingLoansNamesMixedItemsInOneQueryWithoutTheirText() {
        String subject = UUID.randomUUID().toString();
        for (int i = 0; i < 3; i++) {
            loans.borrow(new User(subject, null), bookWithLicences(2), null);
        }
        for (int i = 0; i < 2; i++) {
            loans.borrow(new User(subject, null), journalWithLicences(2), null);
        }
        SqlRecorder.clear();

        var page = loans.list(subject, LoanStatus.ACTIVE, 0, 20);

        assertThat(page.getContent()).hasSize(5)
                .extracting(loan -> loan.kind()).containsExactlyInAnyOrder(ItemKind.BOOK, ItemKind.BOOK, ItemKind.BOOK,
                        ItemKind.JOURNAL, ItemKind.JOURNAL);
        var catalogQueries = SqlRecorder.statements().stream().filter(sql -> sql.contains("catalog_item")).toList();
        assertThat(catalogQueries).hasSize(1);
        assertThat(catalogQueries.get(0).toLowerCase()).doesNotContain("description").doesNotContain("object_prefix");
    }

    @Test
    void thePageReferenceIsReadOnlyWhenAReaderAsksForAPage() {
        UUID book = bookWithLicences(2);
        String subject = UUID.randomUUID().toString();
        UUID loanId = loans.borrow(new User(subject, null), book, null).id();

        SqlRecorder.clear();
        loanContent.reading(subject, loanId);
        assertThat(SqlRecorder.statements()).noneMatch(sql -> sql.toLowerCase().contains("object_prefix"));

        SqlRecorder.clear();
        loanContent.bookPage(subject, loanId, 1);
        assertThat(SqlRecorder.statements()).anyMatch(sql -> sql.toLowerCase().contains("object_prefix"));
    }

    /** However many articles a journal has, listing them for a reader is one query on article, not one per article. */
    @Test
    void listingAJournalsArticlesIsOneQueryNoMatterHowManyThereAre() {
        UUID journal = journalWithLicences(2);
        for (int position = 3; position <= 14; position++) {
            jdbc.update("insert into article (journal_id, title, authors, abstract, object_prefix, total_pages, page_format, start_page) "
                    + "values (?, 'Article ' || ?, 'Test', 'Test', ?, 2, 'PNG', ?)",
                    journal, position, "journals/" + journal + "/articles/" + position + "/v1", position * 10);
        }
        String subject = UUID.randomUUID().toString();
        UUID loanId = loans.borrow(new User(subject, null), journal, null).id();
        SqlRecorder.clear();

        var reading = loanContent.reading(subject, loanId);

        assertThat(reading.articles()).hasSize(14);
        assertThat(SqlRecorder.statements().stream().filter(sql -> sql.toLowerCase().contains("from article")).count()).isOne();
    }
}
