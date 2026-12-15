package com.example.elibrary.content;

import org.springframework.core.io.Resource;

/**
 * Opens a stored file by its object key. That is all it does.
 *
 * <p>It knows nothing about loans, users or tokens: the caller has already decided that this reader may see this
 * file, and passes a key that came from the catalogue, never from a request. A different store (for example S3) is a
 * different implementation of this interface, and nothing that decides who may read changes.
 */
public interface ContentStorage {

    /**
     * Opens the file for reading. The resource is a handle: the bytes are read only as the response is written, so a
     * large file is streamed and never held in memory.
     *
     * @throws com.example.elibrary.shared.ApiException with CONTENT_UNAVAILABLE if the key is not acceptable or the
     *         file is missing, unreadable, empty or not a PDF. The message never says why, or where.
     */
    Resource open(String objectKey);
}
