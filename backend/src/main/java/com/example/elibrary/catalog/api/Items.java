package com.example.elibrary.catalog.api;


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

    /**
     * Where an item's file is, as the catalogue records it: a relative object key and the content type. It is a
     * reference only and is never returned to a client; the lending module hands it to the content storage after it
     * has decided the reader may read.
     */
    public record ContentRef(String objectKey, String contentType) {
    }
}
