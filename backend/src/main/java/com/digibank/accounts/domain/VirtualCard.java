package com.digibank.accounts.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * Virtual debit card linked to a checking account with optimistic locking on spend controls.
 */
@Entity
@Table(name = "virtual_cards")
public class VirtualCard {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "owner_user_id", nullable = false, updatable = false)
    private UUID ownerUserId;

    @Column(name = "masked_pan", nullable = false, length = 19, updatable = false)
    private String maskedPan;

    @Column(name = "expiry_month", nullable = false, updatable = false)
    private short expiryMonth;

    @Column(name = "expiry_year", nullable = false, updatable = false)
    private short expiryYear;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private CardStatus status;

    @Column(name = "daily_limit_minor", nullable = false)
    private long dailyLimitMinor;

    @Column(name = "online_enabled", nullable = false)
    private boolean onlineEnabled;

    @Column(name = "international_enabled", nullable = false)
    private boolean internationalEnabled;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected VirtualCard() {
    }

    public VirtualCard(
            UUID id,
            UUID accountId,
            UUID ownerUserId,
            String maskedPan,
            short expiryMonth,
            short expiryYear,
            long dailyLimitMinor
    ) {
        Instant now = Instant.now();
        this.id = id;
        this.accountId = accountId;
        this.ownerUserId = ownerUserId;
        this.maskedPan = maskedPan;
        this.expiryMonth = expiryMonth;
        this.expiryYear = expiryYear;
        this.status = CardStatus.ACTIVE;
        this.dailyLimitMinor = dailyLimitMinor;
        this.onlineEnabled = true;
        this.internationalEnabled = false;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getOwnerUserId() {
        return ownerUserId;
    }

    public String getMaskedPan() {
        return maskedPan;
    }

    public short getExpiryMonth() {
        return expiryMonth;
    }

    public short getExpiryYear() {
        return expiryYear;
    }

    public CardStatus getStatus() {
        return status;
    }

    public long getDailyLimitMinor() {
        return dailyLimitMinor;
    }

    public boolean isOnlineEnabled() {
        return onlineEnabled;
    }

    public boolean isInternationalEnabled() {
        return internationalEnabled;
    }

    public long getVersion() {
        return version;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void updateControls(
            CardStatus status,
            long dailyLimitMinor,
            boolean onlineEnabled,
            boolean internationalEnabled
    ) {
        if (this.status == CardStatus.CANCELLED) {
            throw new IllegalStateException("Cancelled cards cannot be modified");
        }
        if (dailyLimitMinor <= 0) {
            throw new IllegalArgumentException("Daily limit must be positive");
        }
        this.status = status;
        this.dailyLimitMinor = dailyLimitMinor;
        this.onlineEnabled = onlineEnabled;
        this.internationalEnabled = internationalEnabled;
        this.updatedAt = Instant.now();
    }
}
