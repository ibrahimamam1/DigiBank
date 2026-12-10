package com.digibank.compliance.web;

import com.digibank.compliance.domain.ComplianceCaseStatus;
import com.digibank.compliance.domain.ReconciliationRun;
import com.digibank.compliance.service.ComplianceService;
import com.digibank.compliance.service.ReconciliationService;
import com.digibank.compliance.web.ComplianceDtos.CaseDecisionRequest;
import com.digibank.compliance.web.ComplianceDtos.ComplianceCaseDetail;
import com.digibank.compliance.web.ComplianceDtos.ComplianceCaseSummary;
import com.digibank.compliance.web.ComplianceDtos.InspectorJournalEntry;
import com.digibank.compliance.web.ComplianceDtos.ReversalRequest;
import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.ledger.service.IdempotencyService;
import com.digibank.ledger.service.IdempotencyService.IdempotentResult;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Compliance Back-Office endpoints for fraud case review, post-settlement reversals,
 * double-entry ledger inspection, and automated three-tier reconciliation.
 */
@RestController
@RequestMapping("/api/v1/compliance")
@PreAuthorize("hasAnyRole('COMPLIANCE_OFFICER', 'ADMIN')")
public class ComplianceController {

    private final ComplianceService complianceService;
    private final ReconciliationService reconciliationService;
    private final IdempotencyService idempotencyService;

    public ComplianceController(
            ComplianceService complianceService,
            ReconciliationService reconciliationService,
            IdempotencyService idempotencyService
    ) {
        this.complianceService = complianceService;
        this.reconciliationService = reconciliationService;
        this.idempotencyService = idempotencyService;
    }

    @GetMapping("/status")
    public Map<String, Object> status(@AuthenticationPrincipal AuthenticatedUser user) {
        return Map.of(
                "portal", "COMPLIANCE_WORKBENCH",
                "officerEmail", user.getEmail(),
                "role", user.getRole().name()
        );
    }

    @GetMapping("/cases")
    public List<ComplianceCaseSummary> listCases(
            @RequestParam(required = false) ComplianceCaseStatus status
    ) {
        return complianceService.listCases(status);
    }

    @GetMapping("/cases/{caseId}")
    public ComplianceCaseDetail getCase(@PathVariable UUID caseId) {
        return complianceService.getCaseDetail(caseId);
    }

    @PostMapping("/cases/{caseId}/decision")
    public ResponseEntity<ComplianceCaseDetail> submitDecision(
            @AuthenticationPrincipal AuthenticatedUser officer,
            @PathVariable UUID caseId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody CaseDecisionRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentResult<ComplianceCaseDetail> result = idempotencyService.execute(
                officer.getUserId(),
                "POST:/api/v1/compliance/cases/" + caseId + "/decision",
                idempotencyKey,
                request,
                HttpStatus.OK.value(),
                ComplianceCaseDetail.class,
                () -> complianceService.executeDecision(
                        caseId,
                        officer.getUserId(),
                        officer.getRole().name(),
                        request,
                        extractIp(httpRequest)
                )
        );
        return ResponseEntity.status(result.httpStatus())
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .body(result.body());
    }

    @PostMapping("/transfers/{transferId}/reverse")
    public ResponseEntity<InspectorJournalEntry> reverseTransfer(
            @AuthenticationPrincipal AuthenticatedUser officer,
            @PathVariable UUID transferId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @Valid @RequestBody ReversalRequest request,
            HttpServletRequest httpRequest
    ) {
        IdempotentResult<InspectorJournalEntry> result = idempotencyService.execute(
                officer.getUserId(),
                "POST:/api/v1/compliance/transfers/" + transferId + "/reverse",
                idempotencyKey,
                request,
                HttpStatus.CREATED.value(),
                InspectorJournalEntry.class,
                () -> complianceService.reversePostedTransfer(
                        transferId,
                        officer.getUserId(),
                        officer.getRole().name(),
                        request,
                        extractIp(httpRequest)
                )
        );
        return ResponseEntity.status(result.httpStatus())
                .header("Idempotency-Replayed", String.valueOf(result.replayed()))
                .body(result.body());
    }

    @GetMapping("/ledger/search")
    public List<InspectorJournalEntry> searchLedger(@RequestParam(required = false, defaultValue = "") String q) {
        return complianceService.searchLedger(q);
    }

    @GetMapping("/reconciliation/latest")
    public ReconciliationRun getLatestReconciliation() {
        return reconciliationService.getLatestOrRun();
    }

    @GetMapping("/reconciliation/history")
    public List<ReconciliationRun> listReconciliations() {
        return reconciliationService.listRecentRuns();
    }

    @PostMapping("/reconciliation/run")
    public ReconciliationRun runReconciliation(@AuthenticationPrincipal AuthenticatedUser officer) {
        return reconciliationService.runManualSweep(officer.getUserId());
    }

    private static String extractIp(HttpServletRequest request) {
        String forwarded = request.getHeader("X-Forwarded-For");
        if (forwarded != null && !forwarded.isBlank()) {
            return forwarded.split(",")[0].trim();
        }
        return request.getRemoteAddr();
    }
}
