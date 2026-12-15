package com.example.elibrary.lending.repository;

import com.example.elibrary.lending.model.Loan;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import org.springframework.data.domain.Limit;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

public interface LoanRepository extends JpaRepository<Loan, UUID> {

    Optional<Loan> findByIdAndUserUuid(UUID id, UUID userUuid);

    /** One query for "this user's loan": the token's subject is resolved to the user inside it, not in a query of its own. */
    @Query(value = "select l.* from loan l join users u on u.user_uuid = l.user_uuid "
            + "where l.id = :id and u.subject = :subject", nativeQuery = true)
    Optional<Loan> findByIdAndSubject(UUID id, String subject);

    List<Loan> findByUserUuidAndReturnedAtIsNullOrderByDueAt(UUID userUuid);

    /** The overdue loans in a fixed order (oldest first), so a run can walk through them page by page. */
    List<Loan> findByReturnedAtIsNullAndDueAtLessThanEqualOrderByDueAtAscIdAsc(Instant cutoff, Limit limit);

    /** The next page after the loan with this due time and id: keyset paging, so nothing is skipped or repeated. */
    @Query("""
            select l from Loan l
            where l.returnedAt is null and l.dueAt <= :cutoff
              and (l.dueAt > :afterDue or (l.dueAt = :afterDue and l.id > :afterId))
            order by l.dueAt, l.id
            """)
    List<Loan> findOverdueAfter(Instant cutoff, Instant afterDue, UUID afterId, Limit limit);

    Page<Loan> findByUserUuidAndReturnedAtIsNullAndDueAtAfter(UUID userUuid, Instant now, Pageable page);

    @Query("select l from Loan l where l.userUuid = :userUuid and (l.returnedAt is not null or l.dueAt <= :now)")
    Page<Loan> findEnded(UUID userUuid, Instant now, Pageable page);

    Page<Loan> findByUserUuid(UUID userUuid, Pageable page);

    /**
     * Returns 0 if already closed, so a licence is never given back twice. The return time is never before the
     * borrow time, which the database requires, even if two servers' clocks disagree a little.
     */
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update Loan l set l.returnedAt = greatest(:now, l.borrowedAt) where l.id = :id and l.returnedAt is null")
    int close(UUID id, Instant now);

    /**
     * One expired, still-open loan of this item, locked for the caller. SKIP LOCKED means a loan that another
     * transaction is already closing is passed over instead of waited for, so this never blocks or deadlocks.
     */
    @Query(value = "select * from loan where item_id = :itemId and returned_at is null and due_at <= :now "
            + "order by due_at limit 1 for update skip locked", nativeQuery = true)
    Optional<Loan> lockOneOverdue(UUID itemId, Instant now);

    /** Held until commit, keyed by the token subject. Serialises one user's borrows so the loan limit cannot be raced past. */
    @Query(value = "select cast(pg_advisory_xact_lock(hashtext(:subject)) as text)", nativeQuery = true)
    String lockUser(String subject);
}
