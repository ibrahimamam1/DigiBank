package com.digibank.analytics.web;

import com.digibank.analytics.service.AnalyticsEngineService;
import com.digibank.analytics.web.AnalyticsDtos.AccountAnalyticsResponse;
import com.digibank.analytics.web.AnalyticsDtos.MonthlyStatementResponse;
import com.digibank.analytics.web.AnalyticsDtos.SettlementDrawerResponse;
import com.digibank.identity.security.AuthenticatedUser;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Customer endpoints for cached cash-flow forecasts, recurring bill detections,
 * spend anomaly flags, monthly statements, and expandable ledger settlement drawers.
 */
@RestController
@RequestMapping("/api/v1")
public class AnalyticsController {

    private final AnalyticsEngineService analyticsService;

    public AnalyticsController(AnalyticsEngineService analyticsService) {
        this.analyticsService = analyticsService;
    }

    @GetMapping("/analytics/accounts/{accountId}")
    public AccountAnalyticsResponse getAccountAnalytics(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId
    ) {
        return analyticsService.getAccountAnalytics(user.getUserId(), accountId);
    }

    @PostMapping("/analytics/accounts/{accountId}/refresh")
    public AccountAnalyticsResponse refreshAccountAnalytics(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId
    ) {
        return analyticsService.refreshForUserAccount(user.getUserId(), accountId);
    }

    @GetMapping("/accounts/{accountId}/statement")
    public MonthlyStatementResponse getMonthlyStatement(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            @RequestParam(required = false) Integer year,
            @RequestParam(required = false) Integer month
    ) {
        LocalDate now = LocalDate.now(ZoneOffset.UTC);
        int effectiveYear = year != null ? year : now.getYear();
        int effectiveMonth = month != null ? month : now.getMonthValue();
        return analyticsService.getMonthlyStatement(user.getUserId(), accountId, effectiveYear, effectiveMonth);
    }

    @GetMapping("/accounts/{accountId}/ledger/{journalEntryId}/legs")
    public SettlementDrawerResponse getSettlementDrawer(
            @AuthenticationPrincipal AuthenticatedUser user,
            @PathVariable UUID accountId,
            @PathVariable UUID journalEntryId
    ) {
        return analyticsService.getJournalLegsForAccount(user.getUserId(), accountId, journalEntryId);
    }
}
