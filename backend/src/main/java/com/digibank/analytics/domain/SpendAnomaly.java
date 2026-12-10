package com.digibank.analytics.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Category-level spending outlier detected via rolling 90-day median and MAD Modified Z-score.
 */
@Entity
@Table(name = "spend_anomalies")
public class SpendAnomaly {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "ledger_line_id", nullable = false)
    private UUID ledgerLineId;

    @Column(name = "category", nullable = false, length = 32)
    private String category;

    @Column(name = "amount_minor", nullable = false)
    private long amountMinor;

    @Column(name = "baseline_median_minor", nullable = false)
    private long baselineMedianMinor;

    @Column(name = "modified_z_score", nullable = false)
    private double modifiedZScore;

    @Enumerated(EnumType.STRING)
    @Column(name = "severity", nullable = false, length = 16)
    private AnomalySeverity severity;

    @Column(name = "explanation", nullable = false, length = 255)
    private String explanation;

    @Column(name = "occurred_at", nullable = false)
    private Instant occurredAt;

    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;

    protected SpendAnomaly() {
    }

    public SpendAnomaly(
            UUID id,
            UUID accountId,
            UUID ledgerLineId,
            String category,
            long amountMinor,
            long baselineMedianMinor,
            double modifiedZScore,
            AnomalySeverity severity,
            String explanation,
            Instant occurredAt
    ) {
        this.id = id;
        this.accountId = accountId;
        this.ledgerLineId = ledgerLineId;
        this.category = category;
        this.amountMinor = amountMinor;
        this.baselineMedianMinor = baselineMedianMinor;
        this.modifiedZScore = modifiedZScore;
        this.severity = severity;
        this.explanation = explanation;
        this.occurredAt = occurredAt;
        this.detectedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public UUID getLedgerLineId() {
        return ledgerLineId;
    }

    public String getCategory() {
        return category;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public long getBaselineMedianMinor() {
        return baselineMedianMinor;
    }

    public double getModifiedZScore() {
        return modifiedZScore;
    }

    public AnomalySeverity getSeverity() {
        return severity;
    }

    public String getExplanation() {
        return explanation;
    }

    public Instant getOccurredAt() {
        return occurredAt;
    }

    public Instant getDetectedAt() {
        return detectedAt;
    }
}
