package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

/** What the database itself refuses to store, without any help from the application. */
class CatalogSchemaTest extends IntegrationTest {

    // ------------------------------------------------ subtype rows need a catalog item of their own type

    @Test
    void aBookNeedsACatalogItem() {
        assertRejected(() -> insertBook(UUID.randomUUID()));
    }

    @Test
    void aJournalNeedsACatalogItem() {
        assertRejected(() -> insertJournal(UUID.randomUUID()));
    }

    @Test
    void aBookCannotBeAttachedToAJournalItem() {
        UUID journalItem = catalogItem("JOURNAL", "A journal");
        insertJournal(journalItem);

        assertRejected(() -> insertBook(journalItem));
    }

    @Test
    void aJournalCannotBeAttachedToABookItem() {
        UUID bookItem = catalogItem("BOOK", "A book");
        insertBook(bookItem);

        assertRejected(() -> insertJournal(bookItem));
    }

    @Test
    void oneItemCannotBeBothABookAndAJournal() {
        UUID item = catalogItem("BOOK", "Only a book");
        insertBook(item);

        // Neither a second subtype row nor changing the item's type is allowed while the book row exists.
        assertRejected(() -> insertJournal(item));
        assertRejected(() -> jdbc.update("update catalog_item set item_type = 'JOURNAL' where id = ?", item));
    }

    @Test
    void anItemTypeMustBeKnown() {
        assertRejected(() -> catalogItem("DVD", "Not supported"));
    }

    // ------------------------------------------------ licences and loans need something to point at

    @Test
    void aLicenceNeedsACatalogItem() {
        assertRejected(() -> jdbc.update("insert into licence (item_id, total_licences, available_licences) "
                + "values (?, 1, 1)", UUID.randomUUID()));
    }

    @Test
    void aLoanNeedsALicence() {
        UUID user = jdbc.queryForObject("insert into users (subject) values (?) returning user_uuid", UUID.class,
                UUID.randomUUID().toString());

        assertRejected(() -> jdbc.update("insert into loan (id, user_uuid, item_id, borrowed_at, due_at) "
                + "values (?, ?, ?, now(), now() + interval '14 days')", UUID.randomUUID(), user, UUID.randomUUID()));
    }

    @Test
    void theLicenceCountersStayWithinTheirBounds() {
        UUID book = bookWithLicences(2);

        assertRejected(() -> jdbc.update("update licence set available_licences = -1 where item_id = ?", book));
        assertRejected(() -> jdbc.update("update licence set available_licences = 3 where item_id = ?", book));
    }

    // ------------------------------------------------ nothing is orphaned silently

    @Test
    void aReferencedCatalogItemCannotBeDeleted() {
        UUID book = bookWithLicences(1);

        // The book row and the licence both point at it, so deleting the item must fail, and it must still be there.
        assertRejected(() -> jdbc.update("delete from catalog_item where id = ?", book));
        assertThat(jdbc.queryForObject("select count(*) from catalog_item where id = ?", Integer.class, book)).isOne();
    }

    @Test
    void aJournalWithArticlesCannotBeDeleted() {
        UUID journal = journalWithLicences(1);

        assertRejected(() -> jdbc.update("delete from journal where item_id = ?", journal));
    }

    // ------------------------------------------------ the one thing a foreign key cannot promise

    /**
     * A foreign key says "a book row must point at a BOOK item", not "every BOOK item must have a book row".
     * So an item can exist without its subtype row. The database allows it; the query in
     * db/catalog-orphans.sql finds it, and the application creates both rows in one transaction.
     */
    @Test
    void anItemWithoutItsSubtypeRowIsPossibleButIsReported() {
        assertThat(itemsWithoutSubtype()).isEmpty();

        UUID orphan = catalogItem("BOOK", "Half created");
        try {
            assertThat(itemsWithoutSubtype()).singleElement()
                    .satisfies(row -> assertThat(row.get("id").toString()).isEqualTo(orphan.toString()));
        } finally {
            jdbc.update("delete from catalog_item where id = ?", orphan);
        }
        assertThat(itemsWithoutSubtype()).isEmpty();
    }

    // ------------------------------------------------ where a file is recorded

    @Test
    void anObjectKeyMustBeAPlainRelativeKey() {
        UUID item = catalogItem("BOOK", "Keyed");
        insertBook(item);
        String good = "books/" + item + "/v1/content.pdf";

        for (String bad : List.of("/etc/passwd", "../x.pdf", "a/../b.pdf", "a/./b.pdf", "a/..", "a//b.pdf", "a/b/",
                "http://host/a.pdf", "C:/a.pdf", "a b.pdf", "a\\b.pdf", ".hidden/x.pdf", "x?sig=1.pdf")) {
            assertRejected(() -> setReference(item, bad, "application/pdf"));
        }
        setReference(item, good, "application/pdf");   // and a good one is accepted
    }

    @Test
    void aReferenceNeedsBothAKeyAndASupportedContentType() {
        UUID item = catalogItem("BOOK", "Typed");
        insertBook(item);

        assertRejected(() -> setReference(item, "books/x/v1/content.pdf", "text/html"));
        assertRejected(() -> setReference(item, "books/x/v1/content.pdf", null));
        assertRejected(() -> setReference(item, null, "application/pdf"));
        setReference(item, null, null);                // no file attached yet is allowed
    }

    @Test
    void articlesFollowTheSameRule() {
        UUID journal = journalWithLicences(1);
        UUID article = articleIds(journal).get(0);

        assertRejected(() -> jdbc.update("update article set object_key = '/abs.pdf' where id = ?", article));
        assertRejected(() -> jdbc.update("update article set object_key = '../x.pdf' where id = ?", article));
        assertRejected(() -> jdbc.update("update article set content_type = 'image/png' where id = ?", article));
    }

    private void setReference(UUID book, String key, String contentType) {
        jdbc.update("update book set object_key = ?, content_type = ? where item_id = ?", key, contentType, book);
    }

    // ------------------------------------------------ helpers

    private void insertBook(UUID itemId) {
        jdbc.update("insert into book (item_id, author) values (?, 'Author')", itemId);
    }

    private void insertJournal(UUID itemId) {
        jdbc.update("insert into journal (item_id, publisher) values (?, 'Publisher')", itemId);
    }

    private static void assertRejected(ThrowingCallable statement) {
        assertThatThrownBy(statement).isInstanceOf(DataIntegrityViolationException.class);
    }
}
