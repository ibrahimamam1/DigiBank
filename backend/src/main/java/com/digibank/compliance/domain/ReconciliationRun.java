package com.digibank.compliance.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Persisted snapshot of an automated or manual three-tier ledger verification sweep.
 */
@Entity
@Table(name = "reconciliation_runs")
public class ReconciliationRun {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "triggered_by", nullable = false, length = 32, updatable = false)
    private String triggeredBy;

    @Column(name = "triggered_by_user_id", updatable = false)
    private UUID triggeredByUserId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24, updatable = false)
    private ReconciliationStatus status;

    @Column(name = "journal_entries_checked", nullable = false, updatable = false)
    private long journalEntriesChecked;

    @Column(name = "unbalanced_journals_count", nullable = false, updatable = false)
    private long unbalancedJournalsCount;

    @Column(name = "currency_imbalance_count", nullable = false, updatable = false)
    private long currencyImbalanceCount;

    @Column(name = "account_balance_mismatches", nullable = false, updatable = false)
    private long accountBalanceMismatches;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "details", nullable = false, columnDefinition = "jsonb", updatable = false)
    private Map<String, Object> details;

    @Column(name = "executed_at", nullable = false, updatable = false)
    private Instant executedAt;

    protected ReconciliationRun() {
    }

    public ReconciliationRun(
            UUID id,
            String triggeredBy,
            UUID triggeredByUserId,
            ReconciliationStatus status,
            long journalEntriesChecked,
            long unbalancedJournalsCount,
            long currencyImbalanceCount,
            long accountBalanceMismatches,
            Map<String, Object> details
    ) {
        this.id = id;
        this.triggeredBy = triggeredBy;
        this.triggeredByUserId = triggeredByUserId;
        this.status = status;
        this.journalEntriesChecked = journalEntriesChecked;
        this.unbalancedJournalsCount = unbalancedJournalsCount;
        this.currencyImbalanceCount = currencyImbalanceCount;
        this.accountBalanceMismatches = accountBalanceMismatches;
        this.details = details;
        this.executedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public String getTriggeredBy() {
        return triggeredBy;
    }

    public UUID getTriggeredByUserId() {
        return triggeredByUserId;
    }

    public ReconciliationStatus getStatus() {
        return status;
    }

    public long getJournalEntriesChecked() {
        return journalEntriesChecked;
    }

    public long getUnbalancedJournalsCount() {
        return unbalancedJournalsCount;
    }

    public long getCurrencyImbalanceCount() {
        return currencyImbalanceCount;
    }

    public long getAccountBalanceMismatches() {
        return accountBalanceMismatches;
    }

    public Map<String, Object> getDetails() {
        return details;
    }

    public Instant getExecutedAt() {
        return executedAt;
    }
}
