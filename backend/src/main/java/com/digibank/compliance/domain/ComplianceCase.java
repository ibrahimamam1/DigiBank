package com.digibank.compliance.domain;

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
 * Compliance analyst review case created for HIGH-risk transfers with optimistic locking.
 */
@Entity
@Table(name = "compliance_cases")
public class ComplianceCase {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "transfer_id", nullable = false, unique = true, updatable = false)
    private UUID transferId;

    @Column(name = "risk_assessment_id", nullable = false, updatable = false)
    private UUID riskAssessmentId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 24)
    private ComplianceCaseStatus status;

    @Column(name = "assigned_officer_id")
    private UUID assignedOfficerId;

    @Column(name = "verdict_rationale", columnDefinition = "text")
    private String verdictRationale;

    @Column(name = "resolved_at")
    private Instant resolvedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected ComplianceCase() {
    }

    public ComplianceCase(UUID id, UUID transferId, UUID riskAssessmentId) {
        Instant now = Instant.now();
        this.id = id;
        this.transferId = transferId;
        this.riskAssessmentId = riskAssessmentId;
        this.status = ComplianceCaseStatus.OPEN;
        this.createdAt = now;
        this.updatedAt = now;
    }

    public UUID getId() {
        return id;
    }

    public UUID getTransferId() {
        return transferId;
    }

    public UUID getRiskAssessmentId() {
        return riskAssessmentId;
    }

    public ComplianceCaseStatus getStatus() {
        return status;
    }

    public UUID getAssignedOfficerId() {
        return assignedOfficerId;
    }

    public String getVerdictRationale() {
        return verdictRationale;
    }

    public Instant getResolvedAt() {
        return resolvedAt;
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

    public void resolve(ComplianceCaseStatus verdict, UUID officerId, String rationale) {
        if (this.status != ComplianceCaseStatus.OPEN) {
            throw new IllegalStateException("Compliance case has already been resolved");
        }
        if (verdict != ComplianceCaseStatus.APPROVED && verdict != ComplianceCaseStatus.REJECTED) {
            throw new IllegalArgumentException("Verdict must be APPROVED or REJECTED");
        }
        Instant now = Instant.now();
        this.status = verdict;
        this.assignedOfficerId = officerId;
        this.verdictRationale = rationale;
        this.resolvedAt = now;
        this.updatedAt = now;
    }
}
