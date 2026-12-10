package com.digibank.transfers.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

/**
 * Recurring scheduled transfer definition executed deterministically via {@code SKIP LOCKED}.
 */
@Entity
@Table(name = "scheduled_transfers")
public class ScheduledTransfer {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "user_id", nullable = false, updatable = false)
    private UUID userId;

    @Column(name = "source_account_id", nullable = false, updatable = false)
    private UUID sourceAccountId;

    @Column(name = "recipient_account_id", nullable = false, updatable = false)
    private UUID recipientAccountId;

    @Column(name = "amount_minor", nullable = false)
    private long amountMinor;

    @Column(name = "currency", nullable = false, length = 3)
    private String currency;

    @Column(name = "category", nullable = false, length = 32)
    private String category;

    @Column(name = "description", nullable = false, length = 255)
    private String description;

    @Column(name = "recurrence_days", nullable = false)
    private int recurrenceDays;

    @Column(name = "next_run_at", nullable = false)
    private Instant nextRunAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private ScheduledTransferStatus status;

    @Column(name = "failure_count", nullable = false)
    private int failureCount;

    @Column(name = "last_error", length = 255)
    private String lastError;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ScheduledTransfer() {
    }

    public ScheduledTransfer(
            UUID id,
            UUID userId,
            UUID sourceAccountId,
            UUID recipientAccountId,
            long amountMinor,
            String currency,
            String category,
            String description,
            int recurrenceDays,
            Instant nextRunAt
    ) {
        Instant now = Instant.now();
        this.id = id;
        this.userId = userId;
        this.sourceAccountId = sourceAccountId;
        this.recipientAccountId = recipientAccountId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.category = category;
        this.description = description;
        this.recurrenceDays = recurrenceDays;
        this.nextRunAt = nextRunAt;
        this.status = ScheduledTransferStatus.ACTIVE;
        this.failureCount = 0;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getUserId() {
        return userId;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public UUID getRecipientAccountId() {
        return recipientAccountId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public String getCurrency() {
        return currency;
    }

    public String getCategory() {
        return category;
    }

    public String getDescription() {
        return description;
    }

    public int getRecurrenceDays() {
        return recurrenceDays;
    }

    public Instant getNextRunAt() {
        return nextRunAt;
    }

    public ScheduledTransferStatus getStatus() {
        return status;
    }

    public int getFailureCount() {
        return failureCount;
    }

    public String getLastError() {
        return lastError;
    }

    public long getVersion() {
        return version;
    }

    public void setStatus(ScheduledTransferStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public void markExecuted(Instant executedAt) {
        this.failureCount = 0;
        this.lastError = null;
        this.nextRunAt = executedAt.plus(recurrenceDays, ChronoUnit.DAYS);
        this.updatedAt = Instant.now();
    }

    public void recordInsufficientFunds(String message) {
        this.failureCount += 1;
        this.lastError = message;
        this.status = ScheduledTransferStatus.PAUSED;
        this.updatedAt = Instant.now();
    }

    public void recordTransientFailure(String message, Instant now) {
        this.failureCount += 1;
        this.lastError = message;
        if (this.failureCount >= 3) {
            this.status = ScheduledTransferStatus.PAUSED;
        } else {
            long backoffMinutes = (long) Math.pow(2, this.failureCount) * 5L;
            this.nextRunAt = now.plus(backoffMinutes, ChronoUnit.MINUTES);
        }
        this.updatedAt = now;
    }
}
