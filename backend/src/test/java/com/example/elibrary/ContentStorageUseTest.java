package com.example.elibrary;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.sql.DataSource;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.PathResource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.example.elibrary.content.ContentStorage;
import com.example.elibrary.lending.LoanService;
import com.example.elibrary.lending.api.Loans.User;
import com.zaxxer.hikari.HikariDataSource;

/** When, and with what, the storage is used. The storage is replaced by a mock so its use can be observed. */
class ContentStorageUseTest extends IntegrationTest {

    @MockitoBean
    ContentStorage storage;

    @Autowired
    MockMvc mvc;
    @Autowired
    LoanService loans;
    @Autowired
    DataSource dataSource;

    @Test
    void browsingAndMetadataNeverTouchTheStorage() throws Exception {
        UUID book = seedBookId("Walden");

        mvc.perform(get("/api/v1/books?size=50")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/books/{id}", book)).andExpect(status().isOk());
        mvc.perform(get("/api/v1/books").param("q", "walden")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/journals?size=50")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/journals/{id}", "20000000-0000-4000-8000-000000000001")).andExpect(status().isOk());
        mvc.perform(get("/api/v1/availability").param("itemIds", book.toString())).andExpect(status().isOk());
        mvc.perform(get("/api/v1/loans").with(user("someone"))).andExpect(status().isOk());

        verifyNoInteractions(storage);
    }

    /** What there is to read is metadata, so it is answered from the database alone. */
    @Test
    void theReadingMetadataNeverTouchesTheStorage() throws Exception {
        UUID book = bookWithLicences(2);
        UUID journal = journalWithLicences(2);
        String subject = "reader-" + UUID.randomUUID();
        UUID bookLoan = loans.borrow(new User(subject, null), book, null).id();
        UUID journalLoan = loans.borrow(new User(subject, null), journal, null).id();

        mvc.perform(get("/api/v1/loans/{id}/content", bookLoan).with(user(subject))).andExpect(status().isOk());
        mvc.perform(get("/api/v1/loans/{id}/content", journalLoan).with(user(subject))).andExpect(status().isOk());

        verifyNoInteractions(storage);
    }

    /**
     * The database work, including the authorisation, is finished before the file is opened, so no transaction and no
     * connection is held while the bytes go out to a possibly slow client.
     */
    @Test
    void theFileIsOpenedOnlyAfterTheDatabaseWorkIsDoneAndWithoutAConnectionHeld() throws Exception {
        UUID book = bookWithLicences(2);
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), book, null).id();
        var inTransaction = new AtomicBoolean(true);
        var connectionsInUse = new AtomicInteger(-1);
        var openedKey = new AtomicReference<String>();
        when(storage.loadPage(anyString())).thenAnswer(invocation -> {
            openedKey.set(invocation.getArgument(0));
            inTransaction.set(TransactionSynchronizationManager.isActualTransactionActive());
            connectionsInUse.set(dataSource.unwrap(HikariDataSource.class).getHikariPoolMXBean().getActiveConnections());
            return new PathResource(STORAGE_ROOT.resolve(pageKeyOfBook(book, 2)));
        });

        mvc.perform(get("/api/v1/loans/{id}/pages/2", loan).with(user(subject))).andExpect(status().isOk());

        assertThat(inTransaction).isFalse();
        assertThat(connectionsInUse).hasValue(0);
        assertThat(openedKey).hasValue(pageKeyOfBook(book, 2));
    }

    /** A client can send whatever it likes; the key the storage is asked for comes from the catalogue alone. */
    @Test
    void theKeyComesFromTheCatalogueAndNeverFromTheRequest() throws Exception {
        UUID book = bookWithLicences(2);
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), book, null).id();
        var openedKey = new AtomicReference<String>();
        when(storage.loadPage(anyString())).thenAnswer(invocation -> {
            openedKey.set(invocation.getArgument(0));
            return new PathResource(STORAGE_ROOT.resolve(pageKeyOfBook(book, 1)));
        });

        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))
                        .param("objectKey", "../../etc/passwd").param("prefix", "../../etc").param("path", "/etc/passwd")
                        .param("key", "x").header("X-Object-Key", "../../etc/passwd"))
                .andExpect(status().isOk());

        assertThat(openedKey).hasValue(pageKeyOfBook(book, 1));
    }

    @Test
    void theStorageIsNeverAskedForAnythingWhenTheReaderMayNotRead() throws Exception {
        UUID book = bookWithLicences(2);
        String subject = "reader-" + UUID.randomUUID();
        UUID loan = loans.borrow(new User(subject, null), book, null).id();

        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user("someone-else"))).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/loans/{id}/pages/99", loan).with(user(subject))).andExpect(status().isNotFound());   // no such page
        mvc.perform(get("/api/v1/loans/{id}/pages/0", loan).with(user(subject))).andExpect(status().isBadRequest());
        makeOverdue(loan);
        mvc.perform(get("/api/v1/loans/{id}/pages/1", loan).with(user(subject))).andExpect(status().isConflict());

        verifyNoInteractions(storage);
    }
}
