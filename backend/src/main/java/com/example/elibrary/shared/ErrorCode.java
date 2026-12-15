package com.example.elibrary.shared;

import org.springframework.http.HttpStatus;

/** Every business error the API can return. Clients branch on the name, not the message. */
public enum ErrorCode {

    BOOK_NOT_FOUND(HttpStatus.NOT_FOUND, "Book not found"),
    JOURNAL_NOT_FOUND(HttpStatus.NOT_FOUND, "Journal not found"),
    ITEM_NOT_FOUND(HttpStatus.NOT_FOUND, "There is no book or journal with this id"),
    ARTICLE_NOT_FOUND(HttpStatus.NOT_FOUND, "This loan has no such article"),
    ARTICLE_REQUIRED(HttpStatus.BAD_REQUEST, "This loan is a journal: read one of its articles instead"),
    CONTENT_UNAVAILABLE(HttpStatus.INTERNAL_SERVER_ERROR, "The content for this item is not available right now"),
    LOAN_NOT_FOUND(HttpStatus.NOT_FOUND, "Loan not found"),
    LOAN_NOT_ACTIVE(HttpStatus.CONFLICT, "This loan has been returned or has expired"),
    ALREADY_BORROWED(HttpStatus.CONFLICT, "You already have this item on loan"),
    LOAN_LIMIT_REACHED(HttpStatus.CONFLICT, "You have reached the maximum number of active loans"),
    NO_LICENCE_AVAILABLE(HttpStatus.CONFLICT, "All licences for this item are on loan"),
    IDEMPOTENCY_KEY_REUSED(HttpStatus.UNPROCESSABLE_ENTITY, "This Idempotency-Key was already used for a different request"),
    RATE_LIMITED(HttpStatus.TOO_MANY_REQUESTS, "Too many requests, retry after the time in the Retry-After header");

    private final HttpStatus status;
    private final String message;

    ErrorCode(HttpStatus status, String message) {
        this.status = status;
        this.message = message;
    }

    public HttpStatus status() {
        return status;
    }

    public String message() {
        return message;
    }
}
