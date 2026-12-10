package com.digibank.risk.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/**
 * Auditable ML risk assessment snapshot persisted per scored transfer.
 */
@Entity
@Table(name = "risk_assessments")
public class RiskAssessment {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "transfer_id", nullable = false, updatable = false)
    private UUID transferId;

    @Column(name = "source_account_id", nullable = false, updatable = false)
    private UUID sourceAccountId;

    @Column(name = "model_version", nullable = false, length = 64, updatable = false)
    private String modelVersion;

    @Column(name = "rule_version", nullable = false, updatable = false)
    private int ruleVersion;

    @Column(name = "risk_score", nullable = false, updatable = false)
    private double riskScore;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision_band", nullable = false, length = 16, updatable = false)
    private RiskBand decisionBand;

    @Enumerated(EnumType.STRING)
    @Column(name = "inference_engine", nullable = false, length = 32, updatable = false)
    private InferenceEngineType inferenceEngine;

    @Column(name = "inference_latency_micros", nullable = false, updatable = false)
    private long inferenceLatencyMicros;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "feature_snapshot", nullable = false, columnDefinition = "jsonb", updatable = false)
    private Map<String, Double> featureSnapshot;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "reason_codes", nullable = false, columnDefinition = "jsonb", updatable = false)
    private List<Map<String, Object>> reasonCodes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected RiskAssessment() {
    }

    public RiskAssessment(
            UUID id,
            UUID transferId,
            UUID sourceAccountId,
            String modelVersion,
            int ruleVersion,
            double riskScore,
            RiskBand decisionBand,
            InferenceEngineType inferenceEngine,
            long inferenceLatencyMicros,
            Map<String, Double> featureSnapshot,
            List<Map<String, Object>> reasonCodes
    ) {
        this.id = id;
        this.transferId = transferId;
        this.sourceAccountId = sourceAccountId;
        this.modelVersion = modelVersion;
        this.ruleVersion = ruleVersion;
        this.riskScore = riskScore;
        this.decisionBand = decisionBand;
        this.inferenceEngine = inferenceEngine;
        this.inferenceLatencyMicros = inferenceLatencyMicros;
        this.featureSnapshot = featureSnapshot;
        this.reasonCodes = reasonCodes;
        this.createdAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public UUID getSourceAccountId() {
        return sourceAccountId;
    }

    public String getModelVersion() {
        return modelVersion;
    }

    public int getRuleVersion() {
        return ruleVersion;
    }

    public double getRiskScore() {
        return riskScore;
    }

    public RiskBand getDecisionBand() {
        return decisionBand;
    }

    public InferenceEngineType getInferenceEngine() {
        return inferenceEngine;
    }

    public long getInferenceLatencyMicros() {
        return inferenceLatencyMicros;
    }

    public Map<String, Double> getFeatureSnapshot() {
        return featureSnapshot;
    }

    public List<Map<String, Object>> getReasonCodes() {
        return reasonCodes;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
