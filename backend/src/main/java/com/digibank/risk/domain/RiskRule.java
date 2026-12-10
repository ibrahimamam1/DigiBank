package com.digibank.risk.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Versioned dynamic fraud banding thresholds and conservative fallback limits.
 */
@Entity
@Table(name = "risk_rules")
public class RiskRule {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "rule_version", nullable = false, unique = true)
    private int ruleVersion;

    @Column(name = "model_version", nullable = false, length = 64)
    private String modelVersion;

    @Column(name = "medium_threshold", nullable = false)
    private double mediumThreshold;

    @Column(name = "high_threshold", nullable = false)
    private double highThreshold;

    @Column(name = "fallback_mfa_amount_minor", nullable = false)
    private long fallbackMfaAmountMinor;

    @Column(name = "fallback_hold_amount_minor", nullable = false)
    private long fallbackHoldAmountMinor;

    @Column(name = "active", nullable = false)
    private boolean active;

    @Column(name = "updated_by_user_id")
    private UUID updatedByUserId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected RiskRule() {
    }

    public RiskRule(
            UUID id,
            int ruleVersion,
            String modelVersion,
            double mediumThreshold,
            double highThreshold,
            long fallbackMfaAmountMinor,
            long fallbackHoldAmountMinor,
            boolean active,
            UUID updatedByUserId
    ) {
        this.id = id;
        this.ruleVersion = ruleVersion;
        this.modelVersion = modelVersion;
        this.mediumThreshold = mediumThreshold;
        this.highThreshold = highThreshold;
        this.fallbackMfaAmountMinor = fallbackMfaAmountMinor;
        this.fallbackHoldAmountMinor = fallbackHoldAmountMinor;
        this.active = active;
        this.updatedByUserId = updatedByUserId;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public int getRuleVersion() {
        return ruleVersion;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public double getMediumThreshold() {
        return mediumThreshold;
    }

    public double getHighThreshold() {
        return highThreshold;
    }

    public long getFallbackMfaAmountMinor() {
        return fallbackMfaAmountMinor;
    }

    public long getFallbackHoldAmountMinor() {
        return fallbackHoldAmountMinor;
    }

    public boolean isActive() {
        return active;
    }

    public void deactivate() {
        this.active = false;
    }
}
