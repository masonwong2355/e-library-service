package com.example.elibrary.content;

import org.springframework.core.io.Resource;

/**
 * Loads one page image by its object key. That is all it does.
 *
 * <p>It knows nothing about loans, users or tokens: the caller has already decided that this reader may see this page,
 * and passes a key that was made from the catalogue's trusted prefix and a checked page number, never one that came
 * from a request. A different store (for example S3) is a different implementation of this interface, and nothing
 * that decides who may read changes.
 */
public interface ContentStorage {

    /**
     * Opens the page for reading. The resource is a handle: the bytes are read only as the response is written, and
     * only for this one page.
     *
     * @throws com.example.elibrary.shared.ApiException with CONTENT_UNAVAILABLE if the key is not acceptable or the
     *         file is missing, unreadable or not a supported image. The message never says why, or where.
     */
    Resource loadPage(String objectKey);
}
