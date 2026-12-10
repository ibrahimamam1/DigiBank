package com.digibank.transfers.domain;

import com.digibank.risk.domain.RiskBand;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Money transfer state machine record linked to risk assessments, holds, MFA challenges, and ledger postings.
 */
@Entity
@Table(name = "transfers")
public class Transfer {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "initiator_user_id", nullable = false, updatable = false)
    private UUID initiatorUserId;

    @Column(name = "source_account_id", nullable = false, updatable = false)
    private UUID sourceAccountId;

    @Column(name = "recipient_account_id", nullable = false, updatable = false)
    private UUID recipientAccountId;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @Column(name = "currency", nullable = false, length = 3, updatable = false)
    private String currency;

    @Column(name = "category", nullable = false, length = 32, updatable = false)
    private String category;

    @Column(name = "description", nullable = false, length = 255, updatable = false)
    private String description;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 32)
    private TransferStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "risk_band", nullable = false, length = 16, updatable = false)
    private RiskBand riskBand;

    @Column(name = "risk_score", nullable = false, updatable = false)
    private double riskScore;

    @Column(name = "journal_entry_id")
    private UUID journalEntryId;

    @Column(name = "hold_id")
    private UUID holdId;

    @Column(name = "mfa_challenge_id")
    private UUID mfaChallengeId;

    @Column(name = "correlation_id", nullable = false, length = 64, updatable = false)
    private String correlationId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Transfer() {
    }

    public Transfer(
            UUID id,
            UUID initiatorUserId,
            UUID sourceAccountId,
            UUID recipientAccountId,
            long amountMinor,
            String currency,
            String category,
            String description,
            TransferStatus status,
            RiskBand riskBand,
            double riskScore,
            UUID journalEntryId,
            UUID holdId,
            UUID mfaChallengeId,
            String correlationId
    ) {
        Instant now = Instant.now();
        this.id = id;
        this.initiatorUserId = initiatorUserId;
        this.sourceAccountId = sourceAccountId;
        this.recipientAccountId = recipientAccountId;
        this.amountMinor = amountMinor;
        this.currency = currency;
        this.category = category;
        this.description = description;
        this.status = status;
        this.riskBand = riskBand;
        this.riskScore = riskScore;
        this.journalEntryId = journalEntryId;
        this.holdId = holdId;
        this.mfaChallengeId = mfaChallengeId;
        this.correlationId = correlationId;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getInitiatorUserId() {
        return initiatorUserId;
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

    public TransferStatus getStatus() {
        return status;
    }

    public RiskBand getRiskBand() {
        return riskBand;
    }

    public double getRiskScore() {
        return riskScore;
    }

    public UUID getJournalEntryId() {
        return journalEntryId;
    }

    public UUID getHoldId() {
        return holdId;
    }

    public UUID getMfaChallengeId() {
        return mfaChallengeId;
    }

    public String getCorrelationId() {
        return correlationId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void markPosted(UUID journalEntryId) {
        this.status = TransferStatus.POSTED;
        this.journalEntryId = journalEntryId;
        this.updatedAt = Instant.now();
    }

    public void markRejected() {
        this.status = TransferStatus.REJECTED;
        this.updatedAt = Instant.now();
    }

    public void markExpired() {
        this.status = TransferStatus.EXPIRED;
        this.updatedAt = Instant.now();
    }

    public void markReversed() {
        this.status = TransferStatus.REVERSED;
        this.updatedAt = Instant.now();
    }
}
