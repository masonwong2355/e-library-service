package com.example.elibrary.lending;

import java.util.UUID;

import org.springframework.stereotype.Service;

import com.example.elibrary.catalog.api.Items.PageRef;
import com.example.elibrary.content.ContentStorage;
import com.example.elibrary.lending.api.Loans.PageImage;
import com.example.elibrary.lending.api.Loans.ReadingMetadata;

/**
 * Hands a reader the pages of what they have borrowed. It is deliberately not transactional.
 *
 * <p>Deciding whether the reader may read, and working out where the page is, is {@link LoanService}'s job and runs in
 * its own short transaction, which has ended by the time a file is opened here. The image's bytes are then written to
 * the client by Spring as the response goes out, with no database connection held. Only a key that came out of that
 * decision is ever passed to the storage; the client never supplies one.
 */
@Service
public class LoanContentService {

    private final LoanService loans;
    private final ContentStorage storage;

    LoanContentService(LoanService loans, ContentStorage storage) {
        this.loans = loans;
        this.storage = storage;
    }

    /** Metadata only: it never touches the storage. */
    public ReadingMetadata reading(String subject, UUID loanId) {
        return loans.readingMetadata(subject, loanId);
    }

    public PageImage bookPage(String subject, UUID loanId, int pageNumber) {
        return load(loans.bookPageRef(subject, loanId, pageNumber));
    }

    public PageImage articlePage(String subject, UUID loanId, UUID articleId, int pageNumber) {
        return load(loans.articlePageRef(subject, loanId, articleId, pageNumber));
    }

    private PageImage load(PageRef page) {
        return new PageImage(storage.loadPage(page.objectKey()), page.mediaType());
    }
}
