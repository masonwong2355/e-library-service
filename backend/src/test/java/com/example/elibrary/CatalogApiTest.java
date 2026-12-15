package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MockMvc;

class CatalogApiTest extends IntegrationTest {

    private static final String COMPUTING_ISSUE_1 = "20000000-0000-4000-8000-000000000001";

    @Autowired
    MockMvc mvc;

    @Test
    void anyoneCanBrowseBooksInPages() throws Exception {
        mvc.perform(get("/api/v1/books?size=2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.page.totalElements").isNumber());
    }

    @Test
    void searchesBooksByTitleAndAuthorIgnoringCase() throws Exception {
        mvc.perform(get("/api/v1/books").param("q", "AUSTEN"))
                .andExpect(jsonPath("$.content[0].title").value("Pride and Prejudice"));
        mvc.perform(get("/api/v1/books").param("q", "dracula"))
                .andExpect(jsonPath("$.content[0].author").value("Bram Stoker"));
    }

    @Test
    void browsingListsOnlyBooksInTitleOrder() throws Exception {
        String body = mvc.perform(get("/api/v1/books?size=50")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        java.util.List<String> titles = com.jayway.jsonpath.JsonPath.read(body, "$.content[*].title");

        assertThat(titles).noneMatch(title -> title.contains("Issue"));
        assertThat(titles.indexOf("Dracula")).isLessThan(titles.indexOf("Frankenstein"));
        assertThat(titles.indexOf("Frankenstein")).isLessThan(titles.indexOf("Pride and Prejudice"));
    }

    @Test
    void searchFindsAMatchInEitherTheTitleOrTheAuthor() throws Exception {
        mvc.perform(get("/api/v1/books").param("q", "thoreau"))      // author only
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.content[0].title").value("Walden"));
        mvc.perform(get("/api/v1/books").param("q", "walden"))       // title only
                .andExpect(jsonPath("$.content[0].author").value("Henry David Thoreau"));
    }

    @Test
    void theCountOfASearchMatchesItsResults() throws Exception {
        // "jane" is in one title (Jane Eyre) and one author (Jane Austen).
        mvc.perform(get("/api/v1/books").param("q", "jane").param("size", "1"))
                .andExpect(jsonPath("$.page.totalElements").value(2))
                .andExpect(jsonPath("$.page.totalPages").value(2));
    }

    @Test
    void aOneOrTwoCharacterTermStillSearchesTitleAndAuthor() throws Exception {
        mvc.perform(get("/api/v1/books").param("q", "ja").param("size", "50"))
                .andExpect(jsonPath("$.content[?(@.title=='Jane Eyre')]").isNotEmpty())
                .andExpect(jsonPath("$.content[?(@.title=='Pride and Prejudice')]").isNotEmpty());
        mvc.perform(get("/api/v1/journals").param("q", "ex"))
                .andExpect(jsonPath("$.content[?(@.publisher=='Example Society')]").isNotEmpty());
    }

    @Test
    void searchTreatsWildcardsAsPlainText() throws Exception {
        mvc.perform(get("/api/v1/books").param("q", "%")).andExpect(jsonPath("$.content.length()").value(0));
        mvc.perform(get("/api/v1/journals").param("q", "_")).andExpect(jsonPath("$.content.length()").value(0));
    }

    @Test
    void bookDetailsShowNeitherTextNorLicences() throws Exception {
        mvc.perform(get("/api/v1/books/{id}", seedBookId("Walden")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.title").value("Walden"))
                .andExpect(jsonPath("$.content").doesNotExist())
                .andExpect(jsonPath("$.totalPages").doesNotExist())     // how long a book is, is told to its reader
                .andExpect(jsonPath("$.availableLicences").doesNotExist());
    }

    /** Where a file lives is internal. No metadata response says it, not even by accident. */
    @Test
    void metadataNeverExposesWhereTheFilesAre() throws Exception {
        UUID book = seedBookId("Walden");
        for (String url : List.of("/api/v1/books?size=50", "/api/v1/books/" + book, "/api/v1/journals?size=50",
                "/api/v1/journals/" + COMPUTING_ISSUE_1, "/api/v1/availability?itemIds=" + book)) {
            String body = mvc.perform(get(url)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();

            assertThat(body).as(url)
                    .doesNotContain("objectKey").doesNotContain("objectPrefix").doesNotContain("object_")
                    .doesNotContain("pageFormat").doesNotContain("page_format").doesNotContain("total_pages")
                    .doesNotContain(".webp").doesNotContain(".png").doesNotContain(".pdf").doesNotContain("v1/")
                    .doesNotContain("sample-content").doesNotContain("/books/");
        }
    }

    @Test
    void browsesAndSearchesJournalsByTitleOrPublisher() throws Exception {
        mvc.perform(get("/api/v1/journals").param("q", "computing"))
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[0].title").value("Journal of Sample Computing - Issue 1"));
        mvc.perform(get("/api/v1/journals").param("q", "issue 2"))
                .andExpect(jsonPath("$.page.totalElements").value(3));
        mvc.perform(get("/api/v1/journals").param("q", "example society"))
                .andExpect(jsonPath("$.content.length()").value(2));
    }

    @Test
    void aJournalListsItsArticlesButNotTheirText() throws Exception {
        mvc.perform(get("/api/v1/journals/{id}", COMPUTING_ISSUE_1))
                .andExpect(jsonPath("$.title").value("Journal of Sample Computing - Issue 1"))
                .andExpect(jsonPath("$.articles.length()").value(3))
                .andExpect(jsonPath("$.articles[0].startPage").value(1))
                .andExpect(jsonPath("$.articles[0].content").doesNotExist())
                .andExpect(jsonPath("$.availableLicences").doesNotExist());
    }

    @Test
    void errorsAreProblemDetailsWithAStableCode() throws Exception {
        UUID unknown = UUID.randomUUID();
        mvc.perform(get("/api/v1/books/{id}", unknown))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("BOOK_NOT_FOUND"));
        mvc.perform(get("/api/v1/journals/{id}", unknown))
                .andExpect(jsonPath("$.code").value("JOURNAL_NOT_FOUND"));
        mvc.perform(get("/api/v1/books/not-a-uuid")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/v1/books?size=51")).andExpect(status().isBadRequest());
    }

    @Test
    void healthAndApiDocsArePublic() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk());
        mvc.perform(get("/v3/api-docs")).andExpect(status().isOk());
    }
}
