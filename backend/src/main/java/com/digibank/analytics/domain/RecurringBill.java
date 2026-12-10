package com.digibank.analytics.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Recurring bill obligation detected from interval and amount clustering over ledger history.
 */
@Entity
@Table(name = "recurring_bills")
public class RecurringBill {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "merchant_label", nullable = false, length = 160)
    private String merchantLabel;

    @Column(name = "category", nullable = false, length = 32)
    private String category;

    @Column(name = "expected_amount_minor", nullable = false)
    private long expectedAmountMinor;

    @Column(name = "interval_days", nullable = false)
    private int intervalDays;

    @Column(name = "next_due_date", nullable = false)
    private LocalDate nextDueDate;

    @Column(name = "confidence", nullable = false)
    private double confidence;

    @Column(name = "detected_at", nullable = false)
    private Instant detectedAt;

    protected RecurringBill() {
    }

    public RecurringBill(
            UUID id,
            UUID accountId,
            String merchantLabel,
            String category,
            long expectedAmountMinor,
            int intervalDays,
            LocalDate nextDueDate,
            double confidence
    ) {
        this.id = id;
        this.accountId = accountId;
        this.merchantLabel = merchantLabel;
        this.category = category;
        this.expectedAmountMinor = expectedAmountMinor;
        this.intervalDays = intervalDays;
        this.nextDueDate = nextDueDate;
        this.confidence = confidence;
        this.detectedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public String getMerchantLabel() {
        return merchantLabel;
    }

    public String getCategory() {
        return category;
    }

    public long getExpectedAmountMinor() {
        return expectedAmountMinor;
    }

    public int getIntervalDays() {
        return intervalDays;
    }

    public LocalDate getNextDueDate() {
        return nextDueDate;
    }

    public double getConfidence() {
        return confidence;
    }

    public Instant getDetectedAt() {
        return detectedAt;
    }
}
