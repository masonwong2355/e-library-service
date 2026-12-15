package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.util.List;
import java.util.UUID;

import javax.imageio.ImageIO;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import com.example.elibrary.catalog.api.Items.PageFormat;
import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

/**
 * Who may read which page of a borrowed work, and what they receive. Every test here uses Spring Security's jwt()
 * helper, which stands in for a signed-in user and bypasses token validation; JwtValidationTest is the one that sends
 * real signed tokens through the real decoder.
 */
class ContentApiTest extends IntegrationTest {

    private static final String READING = "/api/v1/loans/{id}/content";
    private static final String PAGE = "/api/v1/loans/{id}/pages/{page}";
    private static final String ARTICLE_PAGE = "/api/v1/loans/{id}/articles/{articleId}/pages/{page}";

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    private final String alice = "alice-" + UUID.randomUUID();
    private final String bob = "bob-" + UUID.randomUUID();

    // ------------------------------------------------------------------ a book: what there is to read

    @Test
    void theOwnerOfAnActiveLoanIsToldWhatThereIsToRead() throws Exception {
        UUID book = bookTitled("A Tale of Tests", "Tester", 2);
        UUID loan = borrow(alice, book);

        mvc.perform(get(READING, loan).with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.loanId").value(loan.toString()))
                .andExpect(jsonPath("$.itemId").value(book.toString()))
                .andExpect(jsonPath("$.kind").value("BOOK"))
                .andExpect(jsonPath("$.title").value("A Tale of Tests"))
                .andExpect(jsonPath("$.author").value("Tester"))
                .andExpect(jsonPath("$.totalPages").value(3))
                .andExpect(jsonPath("$.dueAt").isNotEmpty())
                .andExpect(jsonPath("$.articles").doesNotExist());
    }

    @Test
    void theReadingMetadataSaysNothingAboutWhereAnyFileIs() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        String body = mvc.perform(get(READING, loan).with(user(alice))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain("objectKey").doesNotContain("objectPrefix").doesNotContain("object_")
                .doesNotContain("page_format").doesNotContain("pageFormat").doesNotContain(".png").doesNotContain(".webp")
                .doesNotContain("v1/").doesNotContain("books/").doesNotContain(STORAGE_ROOT.toString())
                .doesNotContain("content\":").doesNotContain("base64");
    }

    // ------------------------------------------------------------------ a book: pages

    @Test
    void theOwnerReadsTheFirstAndTheLastPageAndGetsOnlyThatPage() throws Exception {
        UUID book = bookWithLicences(3);
        UUID loan = borrow(alice, book);

        for (int page : new int[] { 1, 3 }) {
            mvc.perform(get(PAGE, loan, page).with(user(alice)))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.IMAGE_PNG))
                    .andExpect(content().bytes(Files.readAllBytes(STORAGE_ROOT.resolve(pageKeyOfBook(book, page)))));
        }
        // Each page is different, so what came back really was one page and not the whole work.
        assertThat(Files.readAllBytes(STORAGE_ROOT.resolve(pageKeyOfBook(book, 1))))
                .isNotEqualTo(Files.readAllBytes(STORAGE_ROOT.resolve(pageKeyOfBook(book, 2))));
    }

    @Test
    void aPageIsARealImageSentWithPrivateNoStoreHeaders() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        byte[] body = mvc.perform(get(PAGE, loan, 2).with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                .andExpect(header().stringValues("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline"))
                .andReturn().getResponse().getContentAsByteArray();

        var image = ImageIO.read(new ByteArrayInputStream(body));
        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(160);
    }

    @Test
    void theMediaTypeFollowsTheBooksPageFormat() throws Exception {
        UUID webpBook = bookWithPages("Webp Book", "Tester", 2, 2, PageFormat.WEBP);
        UUID loan = borrow(alice, webpBook);

        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.CONTENT_TYPE, "image/webp"))
                .andExpect(content().bytes(Files.readAllBytes(STORAGE_ROOT.resolve(pageKeyOfBook(webpBook, 1)))));
    }

    @Test
    void aPageNumberBelowOneOrNotANumberIsABadRequest() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        for (String page : List.of("0", "-1", "-100", "abc", "1.5", "10000", "99999999999999999999")) {
            mvc.perform(get(PAGE, loan, page).with(user(alice))).andExpect(status().isBadRequest());
        }
    }

    @Test
    void aPageBeyondTheLastIsNotFound() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));      // three pages

        mvc.perform(get(PAGE, loan, 4).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAGE_NOT_FOUND"));
        mvc.perform(get(PAGE, loan, 9999).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAGE_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ a book: who may read

    @Test
    void aRequestWithoutATokenIsRejected() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        mvc.perform(get(READING, loan)).andExpect(status().isUnauthorized());
        mvc.perform(get(PAGE, loan, 1)).andExpect(status().isUnauthorized());
        mvc.perform(get(ARTICLE_PAGE, loan, UUID.randomUUID(), 1)).andExpect(status().isUnauthorized());
    }

    /** The loan id in a link is not a key: sharing the link gives nobody else access. */
    @Test
    void aSharedPageLinkOnlyWorksForTheUserWhoBorrowed() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        mvc.perform(get(PAGE, loan, 1)).andExpect(status().isUnauthorized());                          // Bob, signed out
        mvc.perform(get(PAGE, loan, 1).with(user(bob))).andExpect(status().isNotFound())             // Bob, signed in
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"));
        mvc.perform(get(READING, loan).with(user(bob))).andExpect(status().isNotFound());
        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isOk());                 // Alice
    }

    @Test
    void anUnknownLoanIsNotFound() throws Exception {
        mvc.perform(get(PAGE, UUID.randomUUID(), 1).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"));
        mvc.perform(get(READING, UUID.randomUUID()).with(user(alice))).andExpect(status().isNotFound());
    }

    /** Alice's token is still valid after she returns the book. What changed is the loan, and the loan decides. */
    @Test
    void aReturnedLoanGrantsNoMorePages() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));
        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isOk());

        loans.returnLoan(alice, loan);

        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
        mvc.perform(get(PAGE, loan, 2).with(user(alice))).andExpect(status().isConflict());
        mvc.perform(get(READING, loan).with(user(alice))).andExpect(status().isConflict());
    }

    @Test
    void anExpiredLoanGrantsNoMorePagesEvenBeforeTheJobHasClosedIt() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));
        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isOk());

        makeOverdue(loan);

        // The job has not run (it is pushed far into the future in tests), so the loan is still open in the database.
        assertThat(jdbc.queryForObject("select returned_at is null from loan where id = ?", Boolean.class, loan)).isTrue();
        mvc.perform(get(PAGE, loan, 2).with(user(alice))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
        mvc.perform(get(READING, loan).with(user(alice))).andExpect(status().isConflict());
    }

    @Test
    void thePageEndpointsDoNotMixUpBooksAndJournals() throws Exception {
        UUID bookLoan = borrow(alice, bookWithLicences(2));
        UUID journalLoan = borrow(alice, journalWithLicences(2));

        mvc.perform(get(ARTICLE_PAGE, bookLoan, UUID.randomUUID(), 1).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
        mvc.perform(get(PAGE, journalLoan, 1).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("PAGE_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ a journal and its articles

    @Test
    void aJournalLoanListsItsArticlesWithTheirPageCounts() throws Exception {
        UUID journal = journalWithLicences(3);
        UUID loan = borrow(alice, journal);
        List<UUID> articles = articleIds(journal);

        mvc.perform(get(READING, loan).with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.kind").value("JOURNAL"))
                .andExpect(jsonPath("$.title").value("Test Journal, Issue 1"))
                .andExpect(jsonPath("$.dueAt").isNotEmpty())
                .andExpect(jsonPath("$.author").doesNotExist())
                .andExpect(jsonPath("$.totalPages").doesNotExist())
                .andExpect(jsonPath("$.articles.length()").value(2))
                .andExpect(jsonPath("$.articles[0].id").value(articles.get(0).toString()))
                .andExpect(jsonPath("$.articles[0].title").value("Article 1"))
                .andExpect(jsonPath("$.articles[0].authors").value("Test Author"))
                .andExpect(jsonPath("$.articles[0].totalPages").value(2))
                .andExpect(jsonPath("$.articles[1].totalPages").value(3))
                .andExpect(jsonPath("$.articles[0].objectPrefix").doesNotExist());
    }

    @Test
    void aJournalLoanLetsTheReaderReadEveryPageOfEachArticle() throws Exception {
        UUID journal = journalWithLicences(3);
        UUID loan = borrow(alice, journal);
        List<UUID> articles = articleIds(journal);

        for (int index = 0; index < articles.size(); index++) {
            int pages = index + 2;
            for (int page = 1; page <= pages; page++) {
                mvc.perform(get(ARTICLE_PAGE, loan, articles.get(index), page).with(user(alice)))
                        .andExpect(status().isOk())
                        .andExpect(content().contentType(MediaType.IMAGE_PNG))
                        .andExpect(content().bytes(Files.readAllBytes(
                                STORAGE_ROOT.resolve(pageKeyOfArticle(articles.get(index), page)))));
            }
            mvc.perform(get(ARTICLE_PAGE, loan, articles.get(index), pages + 1).with(user(alice)))
                    .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("PAGE_NOT_FOUND"));
        }
    }

    @Test
    void anArticleOfAnotherJournalCannotBeReadWithThisLoan() throws Exception {
        UUID mine = journalWithLicences(2);
        UUID someoneElses = journalWithLicences(2);
        UUID loan = borrow(alice, mine);
        UUID foreignArticle = articleIds(someoneElses).get(0);

        mvc.perform(get(ARTICLE_PAGE, loan, foreignArticle, 1).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
        // ... and it is exactly what an article that does not exist looks like.
        mvc.perform(get(ARTICLE_PAGE, loan, UUID.randomUUID(), 1).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
        // And a loan of this journal does not list the other journal's articles either.
        mvc.perform(get(READING, loan).with(user(alice))).andExpect(jsonPath("$.articles.length()").value(2))
                .andExpect(jsonPath("$.articles[?(@.id=='" + foreignArticle + "')]").isEmpty());
    }

    @Test
    void articlePagesAreCheckedLikeBookPages() throws Exception {
        UUID journal = journalWithLicences(3);
        UUID loan = borrow(alice, journal);
        UUID article = articleIds(journal).get(0);

        mvc.perform(get(ARTICLE_PAGE, loan, article, 1).with(user(bob))).andExpect(status().isNotFound());
        mvc.perform(get(ARTICLE_PAGE, loan, "not-a-uuid", 1).with(user(alice))).andExpect(status().isBadRequest());
        mvc.perform(get(ARTICLE_PAGE, loan, article, 0).with(user(alice))).andExpect(status().isBadRequest());
        makeOverdue(loan);
        mvc.perform(get(ARTICLE_PAGE, loan, article, 1).with(user(alice))).andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ when the pages are not right

    @Test
    void aMissingPageFileIsAServerErrorThatSaysNothingAboutTheMachine() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        String key = pageKeyOfBook(book, 2);
        Files.delete(STORAGE_ROOT.resolve(key));

        String body = unavailable(loan, 2);

        assertThat(body).doesNotContain(STORAGE_ROOT.toString()).doesNotContain(key).doesNotContain("books/")
                .doesNotContainIgnoringCase("exception").doesNotContain("NoSuchFile");
        // The other pages are still readable.
        mvc.perform(get(PAGE, loan, 1).with(user(alice))).andExpect(status().isOk());
    }

    @Test
    void aFileThatIsNotTheImageItsNameSaysIsNotServed() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        writeFile(pageKeyOfBook(book, 1), "<html>not an image</html>".getBytes());
        writeFile(pageKeyOfBook(book, 2), new byte[0]);

        unavailable(loan, 1);
        unavailable(loan, 2);
    }

    @Test
    void aBookWithNoPagesPreparedCannotBeRead() throws Exception {
        UUID id = catalogItem("BOOK", "No pages yet");
        jdbc.update("insert into book (item_id, author) values (?, 'Nobody')", id);
        addLicences(id, 1);
        UUID loan = borrow(alice, id);

        mvc.perform(get(READING, loan).with(user(alice))).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("CONTENT_UNAVAILABLE"));
        unavailable(loan, 1);
    }

    // ------------------------------------------------------------------ no way to take the whole work

    @Test
    void thereIsNoEndpointThatDeliversAWholeBookOrArticle() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        for (String path : List.of("/download", "/file", "/pdf", "/content.pdf", "/pages", "/pages/", "/pages/all", "/pages/0",
                "/archive", "/export", "/zip")) {
            mvc.perform(get("/api/v1/loans/{id}" + path, loan).with(user(alice)))
                    .andExpect(result -> assertThat(result.getResponse().getStatus()).as(path).isGreaterThanOrEqualTo(400));
        }
    }

    // ------------------------------------------------------------------ nothing is served as a static file

    @Test
    void aPageFileIsNeverReachableThroughAPlainUrl() throws Exception {
        UUID book = bookWithLicences(2);
        borrow(alice, book);
        String key = pageKeyOfBook(book, 1);

        for (String path : List.of("/" + key, "/sample-content/" + key, "/static/" + key, "/files/" + key,
                "/content/" + key, "/pages/" + key)) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());                    // signed out: not even looked up
            mvc.perform(get(path).with(user(alice))).andExpect(status().isNotFound());      // signed in: there is no such route
        }
    }

    @Test
    void loanResponsesNeverExposeWhereTheFilesAre() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        for (String url : List.of("/api/v1/loans", "/api/v1/loans/" + loan)) {
            String body = mvc.perform(get(url).with(user(alice))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).as(url).doesNotContain("objectKey").doesNotContain("objectPrefix").doesNotContain("object_")
                    .doesNotContain(".png").doesNotContain("v1/");
        }
    }

    // ------------------------------------------------------------------ helpers

    private UUID borrow(String subject, UUID item) {
        return loans.borrow(new User(subject, null), item, null).id();
    }

    /** The page request fails as a server error with the stable code and a body that reveals nothing. */
    private String unavailable(UUID loan, int page) throws Exception {
        return mvc.perform(get(PAGE, loan, page).with(user(alice)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("CONTENT_UNAVAILABLE"))
                .andReturn().getResponse().getContentAsString();
    }
}
