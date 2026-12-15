package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;

/**
 * Who may read a borrowed document, and what they receive. Every test here uses Spring Security's jwt() helper, which
 * stands in for a signed-in user and bypasses token validation; JwtValidationTest is the one that sends real signed
 * tokens through the real decoder.
 */
class ContentApiTest extends IntegrationTest {

    private static final String BOOK_CONTENT = "/api/v1/loans/{id}/content";
    private static final String ARTICLE_CONTENT = "/api/v1/loans/{id}/articles/{articleId}/content";

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;

    private final String alice = "alice-" + UUID.randomUUID();
    private final String bob = "bob-" + UUID.randomUUID();

    // ------------------------------------------------------------------ a book

    @Test
    void theOwnerOfAnActiveLoanReceivesTheBookAsAnInlinePdf() throws Exception {
        UUID book = bookWithLicences(3);
        UUID loan = borrow(alice, book);
        byte[] expected = fileOf(objectKeyOfBook(book));

        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)))
                .andExpect(status().isOk())
                .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"book.pdf\""))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("no-store")))
                .andExpect(header().string(HttpHeaders.CACHE_CONTROL, containsString("private")))
                .andExpect(header().stringValues("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, String.valueOf(expected.length)))
                .andExpect(header().string(HttpHeaders.ACCEPT_RANGES, "bytes"))
                .andExpect(content().bytes(expected));
        assertThat(new String(expected, 0, 5)).isEqualTo("%PDF-");
    }

    @Test
    void aRequestWithoutATokenIsRejected() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        mvc.perform(get(BOOK_CONTENT, loan)).andExpect(status().isUnauthorized());
        mvc.perform(get(BOOK_CONTENT, loan).header(HttpHeaders.RANGE, "bytes=0-9")).andExpect(status().isUnauthorized());
    }

    /** The loan id in a link is not a key: sharing the link gives nobody else access. */
    @Test
    void aSharedLinkOnlyWorksForTheUserWhoBorrowed() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        mvc.perform(get(BOOK_CONTENT, loan)).andExpect(status().isUnauthorized());                        // Bob, signed out
        mvc.perform(get(BOOK_CONTENT, loan).with(user(bob))).andExpect(status().isNotFound())           // Bob, signed in
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"));
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice))).andExpect(status().isOk());              // Alice
    }

    @Test
    void anUnknownLoanIsNotFound() throws Exception {
        mvc.perform(get(BOOK_CONTENT, UUID.randomUUID()).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_FOUND"));
    }

    @Test
    void aReturnedLoanCannotBeRead() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));
        loans.returnLoan(alice, loan);

        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
    }

    @Test
    void anExpiredLoanCannotBeReadEvenBeforeTheJobHasClosedIt() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));
        makeOverdue(loan);

        // The job has not run (it is pushed far into the future in tests), so the loan is still open in the database.
        assertThat(jdbc.queryForObject("select returned_at is null from loan where id = ?", Boolean.class, loan)).isTrue();
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("LOAN_NOT_ACTIVE"));
    }

    @Test
    void aBookLoanHasNoArticles() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        mvc.perform(get(ARTICLE_CONTENT, loan, UUID.randomUUID()).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
    }

    // ------------------------------------------------------------------ a journal and its articles

    @Test
    void aJournalLoanLetsTheReaderOpenEachOfItsArticles() throws Exception {
        UUID journal = journalWithLicences(3);
        UUID loan = borrow(alice, journal);

        for (UUID article : articleIds(journal)) {
            byte[] expected = fileOf(objectKeyOfArticle(article));
            mvc.perform(get(ARTICLE_CONTENT, loan, article).with(user(alice)))
                    .andExpect(status().isOk())
                    .andExpect(content().contentType(MediaType.APPLICATION_PDF))
                    .andExpect(header().string(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"article.pdf\""))
                    .andExpect(content().bytes(expected));
        }
    }

    @Test
    void aJournalLoanIsNotAWholeDocument() throws Exception {
        UUID loan = borrow(alice, journalWithLicences(2));

        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice))).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ARTICLE_REQUIRED"));
    }

    @Test
    void anArticleOfAnotherJournalCannotBeReadWithThisLoan() throws Exception {
        UUID mine = journalWithLicences(2);
        UUID someoneElses = journalWithLicences(2);
        UUID loan = borrow(alice, mine);
        UUID foreignArticle = articleIds(someoneElses).get(0);

        mvc.perform(get(ARTICLE_CONTENT, loan, foreignArticle).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
        // ... and it is exactly what an article that does not exist looks like.
        mvc.perform(get(ARTICLE_CONTENT, loan, UUID.randomUUID()).with(user(alice))).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ARTICLE_NOT_FOUND"));
    }

    @Test
    void articleRequestsAreCheckedLikeBookRequests() throws Exception {
        UUID journal = journalWithLicences(3);
        UUID loan = borrow(alice, journal);
        UUID article = articleIds(journal).get(0);

        mvc.perform(get(ARTICLE_CONTENT, loan, article)).andExpect(status().isUnauthorized());
        mvc.perform(get(ARTICLE_CONTENT, loan, article).with(user(bob))).andExpect(status().isNotFound());
        mvc.perform(get(ARTICLE_CONTENT, loan, "not-a-uuid").with(user(alice))).andExpect(status().isBadRequest());
        makeOverdue(loan);
        mvc.perform(get(ARTICLE_CONTENT, loan, article).with(user(alice))).andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ range requests

    @Test
    void aRangeRequestGetsJustThatPartAndSaysWhichPart() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        byte[] whole = fileOf(objectKeyOfBook(book));

        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(HttpHeaders.RANGE, "bytes=0-9"))
                .andExpect(status().isPartialContent())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes 0-9/" + whole.length))
                .andExpect(header().string(HttpHeaders.CONTENT_LENGTH, "10"))
                .andExpect(content().bytes(Arrays.copyOfRange(whole, 0, 10)));
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(HttpHeaders.RANGE, "bytes=-6"))
                .andExpect(status().isPartialContent())
                .andExpect(content().bytes(Arrays.copyOfRange(whole, whole.length - 6, whole.length)));
    }

    @Test
    void aRangeThatCannotBeMetOrIsMalformedIsRefused() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        long length = fileOf(objectKeyOfBook(book)).length;

        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(HttpHeaders.RANGE, "bytes=" + (length + 1000) + "-"))
                .andExpect(status().isRequestedRangeNotSatisfiable())
                .andExpect(header().string(HttpHeaders.CONTENT_RANGE, "bytes */" + length));
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(HttpHeaders.RANGE, "bytes=abc"))
                .andExpect(status().isRequestedRangeNotSatisfiable());
    }

    /** A range request is a new request: it is checked from the start, like any other. */
    @Test
    void everyRangeRequestPassesTheSameChecks() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));
        var range = HttpHeaders.RANGE;

        mvc.perform(get(BOOK_CONTENT, loan).header(range, "bytes=0-9")).andExpect(status().isUnauthorized());
        mvc.perform(get(BOOK_CONTENT, loan).with(user(bob)).header(range, "bytes=0-9")).andExpect(status().isNotFound());
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(range, "bytes=0-9"))
                .andExpect(status().isPartialContent());

        // Alice is partway through, and the loan ends: the next range is refused.
        makeOverdue(loan);
        mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)).header(range, "bytes=10-19")).andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------ when the file is not right

    @Test
    void aMissingFileIsAServerErrorThatSaysNothingAboutTheMachine() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        String key = objectKeyOfBook(book);
        Files.delete(STORAGE_ROOT.resolve(key));

        String body = unavailable(loan);

        assertThat(body).doesNotContain(STORAGE_ROOT.toString()).doesNotContain(key).doesNotContain("books/")
                .doesNotContainIgnoringCase("exception").doesNotContain("NoSuchFile");
    }

    @Test
    void anEmptyFileIsNotServed() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        writePdf(objectKeyOfBook(book), new byte[0]);

        unavailable(loan);
    }

    @Test
    void aFileThatIsNotAPdfIsNotServed() throws Exception {
        UUID book = bookWithLicences(2);
        UUID loan = borrow(alice, book);
        writePdf(objectKeyOfBook(book), "<html>not a pdf</html>".getBytes());

        unavailable(loan);
    }

    @Test
    void anItemWithNoFileAttachedCannotBeRead() throws Exception {
        UUID id = catalogItem("BOOK", "No file yet");
        jdbc.update("insert into book (item_id, author) values (?, 'Nobody')", id);
        addLicences(id, 1);
        UUID loan = borrow(alice, id);

        unavailable(loan);
    }

    @Test
    void loanResponsesNeverExposeWhereTheFilesAre() throws Exception {
        UUID loan = borrow(alice, bookWithLicences(2));

        for (String url : List.of("/api/v1/loans", "/api/v1/loans/" + loan)) {
            String body = mvc.perform(get(url).with(user(alice))).andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertThat(body).as(url).doesNotContain("objectKey").doesNotContain("object_key")
                    .doesNotContain(".pdf").doesNotContain("v1/content");
        }
    }

    // ------------------------------------------------------------------ nothing is served as a static file

    @Test
    void aContentFileIsNeverReachableThroughAPlainUrl() throws Exception {
        UUID book = bookWithLicences(2);
        borrow(alice, book);
        String key = objectKeyOfBook(book);

        for (String path : List.of("/" + key, "/sample-content/" + key, "/static/" + key, "/files/" + key,
                "/content/" + key, "/" + key.replace("/v1", ""))) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());                    // signed out: not even looked up
            mvc.perform(get(path).with(user(alice))).andExpect(status().isNotFound());      // signed in: there is no such route
        }
    }

    // ------------------------------------------------------------------ helpers

    private UUID borrow(String subject, UUID item) {
        return loans.borrow(new User(subject, null), item, null).id();
    }

    private String unavailable(UUID loan) throws Exception {
        ResultActions result = mvc.perform(get(BOOK_CONTENT, loan).with(user(alice)))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("CONTENT_UNAVAILABLE"));
        return result.andReturn().getResponse().getContentAsString();
    }

    private String objectKeyOfArticle(UUID article) {
        return jdbc.queryForObject("select object_key from article where id = ?", String.class, article);
    }

    private static byte[] fileOf(String key) throws IOException {
        return Files.readAllBytes(STORAGE_ROOT.resolve(key));
    }
}
