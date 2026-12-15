package com.example.elibrary.lending.model;

import java.time.Instant;
import java.util.UUID;

import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/** One user's licence for one book or journal. Open until returned_at is set, by the reader or the job. */
@Entity
@Table(name = "loan")
public class Loan {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    private UUID userUuid;
    private UUID itemId;
    private Instant borrowedAt;
    private Instant dueAt;
    private Instant returnedAt;

    protected Loan() {
    }

    public Loan(UUID userUuid, UUID itemId, Instant borrowedAt, Instant dueAt) {
        this.userUuid = userUuid;
        this.itemId = itemId;
        this.borrowedAt = borrowedAt;
        this.dueAt = dueAt;
    }

    /** An overdue loan grants no access, even before the job has closed it. */
    public boolean isActiveAt(Instant now) {
        return returnedAt == null && dueAt.isAfter(now);
    }

    public UUID getId() {
        return id;
    }

    public UUID getItemId() {
        return itemId;
    }

    public Instant getBorrowedAt() {
        return borrowedAt;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public Instant getReturnedAt() {
        return returnedAt;
    }
}
