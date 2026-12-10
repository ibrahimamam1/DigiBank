package com.digibank.ledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Funds reservation reducing available balance prior to settlement or release.
 */
@Entity
@Table(name = "account_holds")
public class AccountHold {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "transfer_id", updatable = false)
    private UUID transferId;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private HoldStatus status;

    @Column(name = "reason", nullable = false, length = 64, updatable = false)
    private String reason;

    @Column(name = "expires_at", updatable = false)
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AccountHold() {
    }

    public AccountHold(
            UUID id,
            UUID accountId,
            UUID transferId,
            long amountMinor,
            String currency,
            String reason,
            Instant expiresAt
    ) {
        Instant now = Instant.now();
        this.id = id;
        this.accountId = accountId;
        this.transferId = transferId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.status = HoldStatus.ACTIVE;
        this.reason = reason;
        this.expiresAt = expiresAt;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public String getCurrency() {
        return currency;
    }

    public HoldStatus getStatus() {
        return status;
    }

    public String getReason() {
        return reason;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markCaptured() {
        if (this.status != HoldStatus.ACTIVE) {
            throw new IllegalStateException("Only ACTIVE holds can be captured");
        }
        this.status = HoldStatus.CAPTURED;
        this.updatedAt = Instant.now();
    }

    public void markReleased() {
        if (this.status != HoldStatus.ACTIVE) {
            throw new IllegalStateException("Only ACTIVE holds can be released");
        }
        this.status = HoldStatus.RELEASED;
        this.updatedAt = Instant.now();
    }
}
