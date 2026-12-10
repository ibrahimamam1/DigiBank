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
 * Materialized balance view of a customer or internal ledger account using 64-bit integer minor units.
 */
@Entity
@Table(name = "accounts")
public class Account {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "owner_user_id", updatable = false)
    private UUID ownerUserId;

    @Column(name = "account_number", nullable = false, unique = true, length = 32, updatable = false)
    private String accountNumber;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_category", nullable = false, length = 16, updatable = false)
    private AccountCategory accountCategory;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, length = 32, updatable = false)
    private AccountType accountType;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private AccountStatus status;

    @Column(name = "posted_balance_minor", nullable = false)
    private long postedBalanceMinor;

    @Column(name = "pending_holds_minor", nullable = false)
    private long pendingHoldsMinor;

    @Column(name = "available_balance_minor", nullable = false)
    private long availableBalanceMinor;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Account() {
    }

    public Account(
            UUID id,
            UUID ownerUserId,
            String accountNumber,
            AccountCategory accountCategory,
            AccountType accountType,
            String currency
    ) {
        Instant now = Instant.now();
        this.id = id;
        this.ownerUserId = ownerUserId;
        this.accountNumber = accountNumber;
        this.accountCategory = accountCategory;
        this.accountType = accountType;
        this.currency = currency.toUpperCase();
        this.status = AccountStatus.ACTIVE;
        this.postedBalanceMinor = 0L;
        this.pendingHoldsMinor = 0L;
        this.availableBalanceMinor = 0L;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public String getAccountNumber() {
        return accountNumber;
    }

    public AccountCategory getAccountCategory() {
        return accountCategory;
    }

    public AccountType getAccountType() {
        return accountType;
    }

    public String getCurrency() {
        return currency;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public long getPostedBalanceMinor() {
        return postedBalanceMinor;
    }

    public long getPendingHoldsMinor() {
        return pendingHoldsMinor;
    }

    public long getAvailableBalanceMinor() {
        return availableBalanceMinor;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public boolean isCustomerAccount() {
        return accountCategory == AccountCategory.CUSTOMER;
    }

    public void setStatus(AccountStatus status) {
        this.status = status;
        this.updatedAt = Instant.now();
    }

    public void applyPostedDelta(long signedMinorDelta) {
        this.postedBalanceMinor = Math.addExact(this.postedBalanceMinor, signedMinorDelta);
        recomputeAvailable();
    }

    public void placeHold(long amountMinor) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("Hold amount must be positive");
        }
        this.pendingHoldsMinor = Math.addExact(this.pendingHoldsMinor, amountMinor);
        recomputeAvailable();
    }

    public void releaseHold(long amountMinor) {
        if (amountMinor <= 0 || amountMinor > this.pendingHoldsMinor) {
            throw new IllegalArgumentException("Invalid hold release amount");
        }
        this.pendingHoldsMinor -= amountMinor;
        recomputeAvailable();
    }

    public void captureHoldAndDebit(long amountMinor) {
        if (amountMinor <= 0 || amountMinor > this.pendingHoldsMinor) {
            throw new IllegalArgumentException("Invalid hold capture amount");
        }
        this.pendingHoldsMinor -= amountMinor;
        this.postedBalanceMinor = Math.subtractExact(this.postedBalanceMinor, amountMinor);
        recomputeAvailable();
    }

    private void recomputeAvailable() {
        this.availableBalanceMinor = Math.subtractExact(this.postedBalanceMinor, this.pendingHoldsMinor);
        this.updatedAt = Instant.now();
    }
}
