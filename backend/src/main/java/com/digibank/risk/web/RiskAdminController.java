package com.digibank.risk.web;

import com.digibank.identity.security.AuthenticatedUser;
import com.digibank.risk.domain.RiskRule;
import com.digibank.risk.service.OnnxFraudScorer;
import com.digibank.risk.service.RiskScoringService;
import com.digibank.risk.service.RiskScoringService.PsiStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import java.util.Map;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Compliance and admin endpoints for inspecting ML drift (PSI) and tuning dynamic risk thresholds.
 */
@RestController
@RequestMapping("/api/v1")
public class RiskAdminController {

    private final RiskScoringService riskScoringService;
    private final OnnxFraudScorer onnxScorer;

    public RiskAdminController(RiskScoringService riskScoringService, OnnxFraudScorer onnxScorer) {
        this.riskScoringService = riskScoringService;
        this.onnxScorer = onnxScorer;
    }

    public record UpdateThresholdsRequest(
            @DecimalMin("0.05") @DecimalMax("0.90") double mediumThreshold,
            @DecimalMin("0.10") @DecimalMax("0.99") double highThreshold
    ) {
    }

    @GetMapping("/compliance/risk/summary")
    @PreAuthorize("hasAnyRole('COMPLIANCE_OFFICER', 'ADMIN')")
    public Map<String, Object> riskSummary() {
        RiskRule rule = riskScoringService.getActiveRule();
        PsiStatus psi = riskScoringService.computePsiStatus();
        return Map.of(
                "onnxHealthy", onnxScorer.isHealthy(),
                "modelVersion", onnxScorer.getManifest().modelVersion(),
                "evaluation", onnxScorer.getManifest().evaluation(),
                "activeRule", Map.of(
                        "ruleVersion", rule.getRuleVersion(),
                        "mediumThreshold", rule.getMediumThreshold(),
                        "highThreshold", rule.getHighThreshold(),
                        "fallbackMfaAmountMinor", rule.getFallbackMfaAmountMinor(),
                        "fallbackHoldAmountMinor", rule.getFallbackHoldAmountMinor()
                ),
                "psi", psi
        );
    }

    @PutMapping("/admin/risk/thresholds")
    @PreAuthorize("hasRole('ADMIN')")
    public RiskRule updateThresholds(
            @AuthenticationPrincipal AuthenticatedUser admin,
            @Valid @RequestBody UpdateThresholdsRequest request
    ) {
        return riskScoringService.updateThresholds(
                admin.getUserId(),
                request.mediumThreshold(),
                request.highThreshold()
        );
    }
}
