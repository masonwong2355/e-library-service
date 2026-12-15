package com.example.elibrary.catalog.api;

import java.util.UUID;

/** What lending needs to know about a lendable item, which is a book or a journal. */
public final class Items {

    private Items() {
    }

    public enum ItemKind {
        BOOK, JOURNAL
    }

    /** Enough to show a loan. */
    public record ItemLabel(ItemKind kind, String title) {
    }

    /** The image formats a page can be stored in. The catalogue records one per book or article. */
    public enum PageFormat {
        WEBP("image/webp", "webp"),
        PNG("image/png", "png");

        private final String mediaType;
        private final String extension;

        PageFormat(String mediaType, String extension) {
            this.mediaType = mediaType;
            this.extension = extension;
        }

        public String mediaType() {
            return mediaType;
        }

        public String extension() {
            return extension;
        }
    }

    /** What a reader is told about a book on loan: no file reference, only what the reader needs to see. */
    public record ReadableBook(String title, String author, int totalPages) {
    }

    /** One article of a journal on loan, with the number of pages it has. */
    public record ReadableArticle(UUID id, String title, String authors, int totalPages) {
    }

    /**
     * Where one page is, as the catalogue works it out from the item's trusted prefix and a page number that has been
     * checked against the item's page count: a relative object key, and the media type of the image. It is never
     * returned to a client; the lending module hands the key to the content storage once it has decided the reader
     * may read.
     */
    public record PageRef(String objectKey, String mediaType) {
    }
}
