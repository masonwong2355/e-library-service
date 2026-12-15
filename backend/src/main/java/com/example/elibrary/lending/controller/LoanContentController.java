package com.example.elibrary.lending.controller;

import java.util.UUID;

import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.elibrary.lending.LoanContentService;
import com.example.elibrary.lending.api.Loans.Document;
import com.example.elibrary.shared.ErrorCode;
import com.example.elibrary.shared.Errors;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;

/**
 * Where a borrowed document is read. The user is always the token's subject, the loan decides what may be read,
 * and a client never names a file: it names a loan (and, for a journal, an article of that loan's journal).
 *
 * <p>The body is a {@link Resource}, so Spring streams it from disk as it writes the response and, when the
 * request carries a Range header, answers it with 206 Partial Content (or 416 if the range cannot be met). Each range
 * request is a new request and passes through the same checks. Nothing here is transactional.
 */
@RestController
@RequestMapping("/api/v1/loans")
@SecurityRequirement(name = "bearer")
class LoanContentController {

    private final LoanContentService content;

    LoanContentController(LoanContentService content) {
        this.content = content;
    }

    @Operation(summary = "Read a borrowed book",
            description = "Streams the book as a PDF, only while the loan is active. Supports HTTP Range requests. "
                    + "Authorisation is checked each time a request is made; content already downloaded cannot be recalled.")
    @ApiResponse(responseCode = "200", description = "The PDF",
            content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "206", description = "Part of the PDF, answering a Range request",
            content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "416", description = "The requested range cannot be satisfied")
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE, ErrorCode.ARTICLE_REQUIRED,
            ErrorCode.CONTENT_UNAVAILABLE })
    @GetMapping("/{id}/content")
    ResponseEntity<Resource> book(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return pdf(content.book(jwt.getSubject(), id));
    }

    @Operation(summary = "Read an article of a borrowed journal",
            description = "Streams one article as a PDF, only while the loan is active, and only if the article "
                    + "belongs to the journal on loan. The articles of a journal are listed by GET /journals/{id}. "
                    + "Supports HTTP Range requests.")
    @ApiResponse(responseCode = "200", description = "The PDF",
            content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "206", description = "Part of the PDF, answering a Range request",
            content = @Content(mediaType = "application/pdf", schema = @Schema(type = "string", format = "binary")))
    @ApiResponse(responseCode = "416", description = "The requested range cannot be satisfied")
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE, ErrorCode.ARTICLE_NOT_FOUND,
            ErrorCode.CONTENT_UNAVAILABLE })
    @GetMapping("/{id}/articles/{articleId}/content")
    ResponseEntity<Resource> article(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @PathVariable UUID articleId) {
        return pdf(content.article(jwt.getSubject(), id, articleId));
    }

    private static ResponseEntity<Resource> pdf(Document document) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(document.contentType()))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        ContentDisposition.inline().filename(document.filename()).build().toString())
                // Private and never stored by a browser cache or a shared one. A lent file should not outlive the loan
                // in a cache that the loan's rules cannot reach.
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(document.resource());
    }
}
