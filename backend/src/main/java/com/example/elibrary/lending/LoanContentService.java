package com.example.elibrary.lending;

import java.util.UUID;

import org.springframework.stereotype.Service;

import com.example.elibrary.catalog.api.Items.ContentRef;
import com.example.elibrary.content.ContentStorage;
import com.example.elibrary.lending.api.Loans.Document;
import com.example.elibrary.shared.ApiException;
import com.example.elibrary.shared.ErrorCode;

/**
 * Hands a reader the document they have borrowed. It is deliberately not transactional.
 *
 * <p>Deciding whether the reader may read, and finding the file's reference, is {@link LoanService}'s job and runs
 * in its own short transaction, which has ended by the time a file is opened here. The file's bytes are then written
 * to the client by Spring as the response goes out, with no database connection held. Only a reference that came
 * out of that decision is ever passed to the storage; the client never supplies one.
 */
@Service
public class LoanContentService {

    private static final String PDF = "application/pdf";

    private final LoanService loans;
    private final ContentStorage storage;

    LoanContentService(LoanService loans, ContentStorage storage) {
        this.loans = loans;
        this.storage = storage;
    }

    public Document book(String subject, UUID loanId) {
        return open(loans.bookContentRef(subject, loanId), "book.pdf");
    }

    public Document article(String subject, UUID loanId, UUID articleId) {
        return open(loans.articleContentRef(subject, loanId, articleId), "article.pdf");
    }

    private Document open(ContentRef ref, String filename) {
        if (!PDF.equals(ref.contentType())) {
            throw new ApiException(ErrorCode.CONTENT_UNAVAILABLE);
        }
        return new Document(storage.open(ref.objectKey()), PDF, filename);
    }
}
