package com.example.elibrary.lending;

import static com.example.elibrary.shared.ErrorCode.ALREADY_BORROWED;
import static com.example.elibrary.shared.ErrorCode.ARTICLE_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.IDEMPOTENCY_KEY_REUSED;
import static com.example.elibrary.shared.ErrorCode.ITEM_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.LOAN_LIMIT_REACHED;
import static com.example.elibrary.shared.ErrorCode.LOAN_NOT_ACTIVE;
import static com.example.elibrary.shared.ErrorCode.LOAN_NOT_FOUND;
import static com.example.elibrary.shared.ErrorCode.NO_LICENCE_AVAILABLE;
import static com.example.elibrary.shared.ErrorCode.PAGE_NOT_FOUND;

import org.springframework.context.ApplicationEventPublisher;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.example.elibrary.catalog.CatalogService;
import com.example.elibrary.catalog.api.Items.PageRef;
import com.example.elibrary.catalog.api.Items.ReadableBook;
import com.example.elibrary.catalog.api.Items.ItemKind;
import com.example.elibrary.catalog.api.Items.ItemLabel;
import com.example.elibrary.lending.repository.IdempotencyKeyRepository;
import com.example.elibrary.lending.repository.LicenceRepository;
import com.example.elibrary.lending.api.Loans.Availability;
import com.example.elibrary.lending.api.Loans.LoanStatus;
import com.example.elibrary.lending.api.Loans.LoanView;
import com.example.elibrary.lending.api.Loans.ReadingMetadata;
import com.example.elibrary.lending.api.Loans.User;
import com.example.elibrary.lending.model.Loan;
import com.example.elibrary.lending.repository.LoanRepository;
import com.example.elibrary.lending.repository.UserRepository;
import com.example.elibrary.shared.ApiException;

/** Lending owns loans and licences, so a borrow is one local transaction. The catalog is only asked what exists. */
@Service
@Transactional
public class LoanService {

    public static final Duration LOAN_PERIOD = Duration.ofDays(14);
    public static final int MAX_ACTIVE_LOANS = 5;
    static final Duration IDEMPOTENCY_RETENTION = Duration.ofHours(24);
    private static final String BORROW = "BORROW";

    private static final Logger log = LoggerFactory.getLogger(LoanService.class);

    private final LoanRepository loans;
    private final LicenceRepository licences;
    private final IdempotencyKeyRepository idempotencyKeys;
    private final UserRepository users;
    private final CatalogService catalog;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    LoanService(LoanRepository loans, LicenceRepository licences, IdempotencyKeyRepository idempotencyKeys, UserRepository users,
            CatalogService catalog, Clock clock, ApplicationEventPublisher events) {
        this.loans = loans;
        this.licences = licences;
        this.idempotencyKeys = idempotencyKeys;
        this.users = users;
        this.catalog = catalog;
        this.clock = clock;
        this.events = events;
    }

    /**
     * With an idempotency key, a retry of a borrow that already succeeded returns that loan. Only successes
     * are remembered, so a retry after a failure is judged afresh.
     */
    public LoanView borrow(User user, UUID itemId, String idempotencyKey) {
        loans.lockUser(user.subject());
        UUID userUuid = users.save(user.subject(), user.username());
        String requestHash = IdempotencyKeyRepository.fingerprint(BORROW, itemId.toString());
        if (idempotencyKey != null) {
            var earlier = idempotencyKeys.find(userUuid, idempotencyKey);
            if (earlier.isPresent()) {
                return replayBorrow(earlier.get(), requestHash);
            }
        }
        // One catalog read does two jobs: a clear 404 before any limit is checked, and the title and kind the response
        // needs. The licence's foreign key already guarantees that a licence belongs to a catalog item, so this read is
        // not what keeps the data consistent; it is a primary-key lookup on catalog_item and costs one query.
        ItemLabel label = catalog.labels(List.of(itemId)).get(itemId);
        if (label == null) {
            throw new ApiException(ITEM_NOT_FOUND);
        }
        // PostgreSQL keeps microseconds, so the response matches what is stored.
        Instant now = clock.instant().truncatedTo(ChronoUnit.MICROS);

        var open = loans.findByUserUuidAndReturnedAtIsNullOrderByDueAt(userUuid);
        var active = open.stream().filter(loan -> loan.isActiveAt(now)).toList();

        if (active.stream().anyMatch(loan -> loan.getItemId().equals(itemId))) {
            throw new ApiException(ALREADY_BORROWED);
        }
        if (active.size() >= MAX_ACTIVE_LOANS) {
            throw new ApiException(LOAN_LIMIT_REACHED);
        }

        // Only this item's licence row is touched here, never several in one transaction. That removes the one
        // lock-order cycle we found (two borrowers each freeing a different item's licence first). It is not a
        // proof that no deadlock exists, which is why the concurrency tests run it many times.
        // An expired loan of this user and item must go first, or the one-open-loan index would reject the new one.
        open.stream().filter(loan -> loan.getItemId().equals(itemId) && !loan.isActiveAt(now))
                .forEach(loan -> close(loan, now));
        takeLicence(itemId, now);
        Loan loan = loans.saveAndFlush(new Loan(userUuid, itemId, now, now.plus(LOAN_PERIOD)));
        if (idempotencyKey != null) {
            idempotencyKeys.save(userUuid, idempotencyKey, BORROW, requestHash, loan.getId());
        }
        events.publishEvent(new LoanEvents.Borrowed(loan.getId(), itemId));
        return view(loan, label);
    }

    /**
     * Out of licences does not always mean out: an expired loan, of anyone, may still hold one until the
     * job runs. Free those now, one at a time, so a reader never waits for the job.
     */
    private void takeLicence(UUID itemId, Instant now) {
        while (licences.take(itemId) == 0) {
            var expired = loans.lockOneOverdue(itemId, now);
            if (expired.isEmpty()) {
                throw new ApiException(licences.exists(itemId) ? NO_LICENCE_AVAILABLE : ITEM_NOT_FOUND);
            }
            close(expired.get(), now);
        }
    }

    public LoanView returnLoan(String subject, UUID loanId) {
        if (!close(find(subject, loanId), clock.instant())) {
            throw new ApiException(LOAN_NOT_ACTIVE);
        }
        return view(find(subject, loanId));
    }

    @Transactional(readOnly = true)
    public Page<LoanView> list(String subject, LoanStatus status, int page, int size) {
        Optional<UUID> found = users.find(subject);
        if (found.isEmpty()) {
            return Page.empty(PageRequest.of(page, size));
        }
        UUID userUuid = found.get();
        Instant now = clock.instant();
        var byDueDate = PageRequest.of(page, size, Sort.by("dueAt", "id"));
        var newestFirst = PageRequest.of(page, size, Sort.by(Sort.Direction.DESC, "borrowedAt", "id"));
        Page<Loan> loansPage = switch (status) {
            case ACTIVE -> loans.findByUserUuidAndReturnedAtIsNullAndDueAtAfter(userUuid, now, byDueDate);
            case ENDED -> loans.findEnded(userUuid, now, newestFirst);
            case ALL -> loans.findByUserUuid(userUuid, newestFirst);
        };
        Map<UUID, ItemLabel> labels = catalog.labels(loansPage.getContent().stream().map(Loan::getItemId).toList());
        return loansPage.map(loan -> view(loan, labelOf(labels, loan)));
    }

    @Transactional(readOnly = true)
    public LoanView get(String subject, UUID loanId) {
        return view(find(subject, loanId));
    }

    /**
     * What a reader needs to start reading a loan: for a book its title, author and number of pages; for a journal its
     * articles with their page counts. If this user may not read the loan now, it says why (see {@link #activeLoan}).
     */
    @Transactional(readOnly = true)
    public ReadingMetadata readingMetadata(String subject, UUID loanId) {
        Loan loan = activeLoan(subject, loanId);
        ItemLabel label = labelOf(catalog.labels(List.of(loan.getItemId())), loan);
        if (label.kind() == ItemKind.BOOK) {
            ReadableBook book = catalog.readableBook(loan.getItemId());
            return new ReadingMetadata(loan.getId(), loan.getItemId(), ItemKind.BOOK, book.title(), book.author(),
                    book.totalPages(), loan.getDueAt(), null);
        }
        return new ReadingMetadata(loan.getId(), loan.getItemId(), ItemKind.JOURNAL, label.title(), null, null,
                loan.getDueAt(), catalog.readableArticles(loan.getItemId()));
    }

    /**
     * Where one page of a book on loan is, if this user may read it now. The transaction ends here, before any file is
     * opened, so no database connection is held while an image is sent to a slow client.
     *
     * <p>The checks, in order: the loan is this user's (anyone else's is "not found"), it has not been returned or
     * expired (the same rule as everywhere else: {@code isActiveAt}), it is a book, and the page exists. They are
     * repeated on every request: a loan that ends between two pages grants no more.
     */
    @Transactional(readOnly = true)
    public PageRef bookPageRef(String subject, UUID loanId, int pageNumber) {
        Loan loan = activeLoan(subject, loanId);
        if (kindOf(loan) != ItemKind.BOOK) {
            throw new ApiException(PAGE_NOT_FOUND);
        }
        return catalog.bookPage(loan.getItemId(), pageNumber);
    }

    /** As {@link #bookPageRef}, for one page of one article of the journal on loan. An article of another journal is not found. */
    @Transactional(readOnly = true)
    public PageRef articlePageRef(String subject, UUID loanId, UUID articleId, int pageNumber) {
        Loan loan = activeLoan(subject, loanId);
        if (kindOf(loan) != ItemKind.JOURNAL) {
            throw new ApiException(ARTICLE_NOT_FOUND);
        }
        return catalog.articlePage(loan.getItemId(), articleId, pageNumber);
    }

    /** The one place that decides a loan may be read: it is this user's, and it is active right now. */
    private Loan activeLoan(String subject, UUID loanId) {
        Loan loan = find(subject, loanId);
        if (!loan.isActiveAt(clock.instant())) {
            throw new ApiException(LOAN_NOT_ACTIVE);
        }
        return loan;
    }

    private ItemKind kindOf(Loan loan) {
        ItemLabel label = catalog.label(loan.getItemId());
        if (label == null) {
            throw new IllegalStateException("Loan " + loan.getId() + " refers to an item missing from the catalog");
        }
        return label.kind();
    }

    @Transactional(readOnly = true)
    public Map<UUID, Availability> availability(Collection<UUID> itemIds) {
        var result = new HashMap<UUID, Availability>();
        licences.find(itemIds, clock.instant())
                .forEach((id, counts) -> result.put(id, new Availability(counts.total(), counts.available())));
        return result;
    }

    /** Where a run of the overdue job has got to. Loans are visited oldest first, then by id. */
    record OverdueRef(UUID id, Instant dueAt) {
    }

    /** The next page of overdue loans after {@code after} (or the first page when it is null). */
    @Transactional(readOnly = true)
    List<OverdueRef> overdueBatch(OverdueRef after, int size) {
        Instant cutoff = clock.instant();
        var limit = Limit.of(size);
        List<Loan> page = after == null
                ? loans.findByReturnedAtIsNullAndDueAtLessThanEqualOrderByDueAtAscIdAsc(cutoff, limit)
                : loans.findOverdueAfter(cutoff, after.dueAt(), after.id(), limit);
        return page.stream().map(loan -> new OverdueRef(loan.getId(), loan.getDueAt())).toList();
    }

    void expire(UUID loanId) {
        loans.findById(loanId).ifPresent(loan -> close(loan, clock.instant()));
    }

    void purgeIdempotencyKeys() {
        idempotencyKeys.deleteOlderThan(IDEMPOTENCY_RETENTION);
    }

    /** The key must come from the same operation with the same request, or it was reused by mistake. */
    private LoanView replayBorrow(IdempotencyKeyRepository.Entry earlier, String requestHash) {
        if (!BORROW.equals(earlier.operation()) || !earlier.requestHash().equals(requestHash)) {
            throw new ApiException(IDEMPOTENCY_KEY_REUSED);
        }
        return view(loans.findById(earlier.resourceId()).orElseThrow());
    }

    private boolean close(Loan loan, Instant now) {
        if (loans.close(loan.getId(), now) == 0) {
            return false;
        }
        if (licences.giveBack(loan.getItemId()) == 0) {
            throw new IllegalStateException("No licence is out for item " + loan.getItemId());
        }
        events.publishEvent(new LoanEvents.Closed(loan.getId(), loan.getItemId()));
        return true;
    }

    /** Another user's loan is reported as missing, so loan ids reveal nothing. */
    private Loan find(String subject, UUID loanId) {
        return loans.findByIdAndSubject(loanId, subject).orElseThrow(() -> new ApiException(LOAN_NOT_FOUND));
    }

    private LoanView view(Loan loan) {
        return view(loan, labelOf(catalog.labels(List.of(loan.getItemId())), loan));
    }

    private static ItemLabel labelOf(Map<UUID, ItemLabel> labels, Loan loan) {
        ItemLabel label = labels.get(loan.getItemId());
        if (label == null) {
            throw new IllegalStateException("Loan " + loan.getId() + " refers to an item missing from the catalog");
        }
        return label;
    }

    private static LoanView view(Loan loan, ItemLabel label) {
        return new LoanView(loan.getId(), loan.getItemId(), label.kind(), label.title(), loan.getBorrowedAt(),
                loan.getDueAt(), loan.getReturnedAt());
    }
}
