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
import com.example.elibrary.lending.api.Loans.PageImage;
import com.example.elibrary.lending.api.Loans.ReadingMetadata;
import com.example.elibrary.shared.ErrorCode;
import com.example.elibrary.shared.Errors;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;

/**
 * Where a borrowed work is read, one page at a time. The user is always the token's subject, the loan decides what may
 * be read, and a client never names a file: it names a loan, an article of that loan's journal, and a page number.
 * Nothing here returns a whole book or article, and every page is authorised afresh. Nothing here is transactional.
 */
@RestController
@RequestMapping("/api/v1/loans")
@SecurityRequirement(name = "bearer")
class LoanContentController {

    private static final String PAGE_NUMBER = "The page to read, counting from 1";

    private final LoanContentService content;

    LoanContentController(LoanContentService content) {
        this.content = content;
    }

    @Operation(summary = "What there is to read on a loan",
            description = "For a book: title, author and number of pages. For a journal: its title and its articles, each "
                    + "with its number of pages. Only while the loan is active. It never returns content, and never says "
                    + "where any file is.")
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE, ErrorCode.CONTENT_UNAVAILABLE })
    @GetMapping("/{id}/content")
    ReadingMetadata reading(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return content.reading(jwt.getSubject(), id);
    }

    @Operation(summary = "Read one page of a borrowed book",
            description = "Returns that one page as an image. The loan is checked on every request, so a loan that has "
                    + "ended grants no further pages. Pages already delivered cannot be taken back.")
    @ApiResponse(responseCode = "200", description = "The page image",
            content = { @Content(mediaType = "image/webp", schema = @Schema(type = "string", format = "binary")),
                        @Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary")) })
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE, ErrorCode.PAGE_NOT_FOUND, ErrorCode.CONTENT_UNAVAILABLE })
    @GetMapping("/{id}/pages/{pageNumber}")
    ResponseEntity<Resource> bookPage(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @Parameter(description = PAGE_NUMBER, schema = @Schema(minimum = "1", maximum = "9999"))
            @PathVariable @Min(1) @Max(9999) int pageNumber) {
        return image(content.bookPage(jwt.getSubject(), id, pageNumber));
    }

    @Operation(summary = "Read one page of an article of a borrowed journal",
            description = "As for a book, for one article of the journal on loan. The article must belong to that "
                    + "journal; the articles of a journal are listed by GET /loans/{id}/content.")
    @ApiResponse(responseCode = "200", description = "The page image",
            content = { @Content(mediaType = "image/webp", schema = @Schema(type = "string", format = "binary")),
                        @Content(mediaType = "image/png", schema = @Schema(type = "string", format = "binary")) })
    @Errors({ ErrorCode.LOAN_NOT_FOUND, ErrorCode.LOAN_NOT_ACTIVE, ErrorCode.ARTICLE_NOT_FOUND,
            ErrorCode.PAGE_NOT_FOUND, ErrorCode.CONTENT_UNAVAILABLE })
    @GetMapping("/{id}/articles/{articleId}/pages/{pageNumber}")
    ResponseEntity<Resource> articlePage(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id,
            @PathVariable UUID articleId,
            @Parameter(description = PAGE_NUMBER, schema = @Schema(minimum = "1", maximum = "9999"))
            @PathVariable @Min(1) @Max(9999) int pageNumber) {
        return image(content.articlePage(jwt.getSubject(), id, articleId, pageNumber));
    }

    private static ResponseEntity<Resource> image(PageImage page) {
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(page.mediaType()))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.inline().build().toString())
                // Private and never stored by a browser cache or a shared one. A lent page should not outlive the loan
                // in a cache that the loan's rules cannot reach.
                .cacheControl(CacheControl.noStore().cachePrivate())
                .header("X-Content-Type-Options", "nosniff")
                .body(page.resource());
    }
}
