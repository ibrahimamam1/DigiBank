package com.digibank.compliance.web;

import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.LedgerDirection;
import com.digibank.risk.domain.InferenceEngineType;
import com.digibank.risk.domain.RiskBand;
import com.digibank.transfers.domain.TransferStatus;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Request and response DTOs for Compliance fraud review, reversals, and ledger inspection.
 */
public final class ComplianceDtos {

    private ComplianceDtos() {
    }

    public record CaseDecisionRequest(
            @NotNull(message = "Expected version is required")
            Long version,

            @NotNull(message = "Verdict is required")
            ComplianceCaseStatus verdict,

            @NotBlank(message = "Rationale note is required")
            @Size(min = 5, max = 1000, message = "Rationale must be 5 to 1000 characters")
            String rationale
    ) {
    }

    public record ReversalRequest(
            @NotBlank(message = "Reversal rationale is required")
            @Size(min = 5, max = 1000, message = "Rationale must be 5 to 1000 characters")
            String rationale
    ) {
    }

    public record ComplianceCaseSummary(
            UUID caseId,
            UUID transferId,
            ComplianceCaseStatus status,
            long version,
            long amountMinor,
            String currency,
            String sourceAccountNumber,
            String recipientAccountNumber,
            String senderEmail,
            double riskScore,
            RiskBand riskBand,
            InferenceEngineType inferenceEngine,
            Instant createdAt,
            Instant resolvedAt
    ) {
    }

    public record LinkedEntitySummary(
            long priorTransfersBetweenPair,
            long distinctSendersToRecipient30d,
            long senderTransfersLast24h,
            long senderVolumeLast24hMinor
    ) {
    }

    public record ComplianceCaseDetail(
            UUID caseId,
            ComplianceCaseStatus status,
            long version,
            String verdictRationale,
            UUID assignedOfficerId,
            Instant resolvedAt,
            UUID transferId,
            TransferStatus transferStatus,
            long amountMinor,
            String currency,
            String category,
            String description,
            String sourceAccountNumber,
            String recipientAccountNumber,
            String senderEmail,
            String senderName,
            UUID journalEntryId,
            double riskScore,
            RiskBand riskBand,
            InferenceEngineType inferenceEngine,
            long inferenceLatencyMicros,
            String modelVersion,
            int ruleVersion,
            List<Map<String, Object>> reasonCodes,
            Map<String, Double> featureSnapshot,
            LinkedEntitySummary linkedEntities,
            Instant createdAt
    ) {
    }

    public record InspectorLedgerLeg(
            UUID lineId,
            UUID accountId,
            String accountNumber,
            AccountCategory accountCategory,
            LedgerDirection direction,
            long amountMinor,
            String currency,
            long balanceAfterMinor
    ) {
    }

    public record InspectorAuditEntry(
            UUID id,
            String actionType,
            String actorRole,
            String correlationId,
            Map<String, Object> afterState,
            Instant createdAt
    ) {
    }

    public record InspectorJournalEntry(
            UUID journalEntryId,
            String referenceType,
            UUID referenceId,
            String description,
            UUID reversesEntryId,
            UUID transferId,
            TransferStatus transferStatus,
            Instant createdAt,
            List<InspectorLedgerLeg> legs,
            List<InspectorAuditEntry> auditTrail
    ) {
    }
}
