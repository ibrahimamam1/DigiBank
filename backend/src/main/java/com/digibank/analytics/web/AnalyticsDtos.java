package com.digibank.analytics.web;

import com.digibank.analytics.domain.AnomalySeverity;
import com.digibank.ledger.domain.AccountCategory;
import com.digibank.ledger.domain.LedgerDirection;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * DTOs for cash-flow forecasts, recurring bill detections, Modified Z-score anomalies,
 * monthly PDF statement payloads, and expandable settlement drawers.
 */
public final class AnalyticsDtos {

    private AnalyticsDtos() {
    }

    public record HistoricalBalancePoint(
            LocalDate date,
            long balanceMinor
    ) {
    }

    public record ForecastPoint(
            LocalDate date,
            long projectedBalanceMinor,
            long lowerBoundMinor,
            long upperBoundMinor
    ) {
    }

    public record RecurringBillDto(
            UUID id,
            String merchantLabel,
            String category,
            long expectedAmountMinor,
            int intervalDays,
            LocalDate nextDueDate,
            double confidence
    ) {
    }

    public record SpendAnomalyDto(
            UUID id,
            UUID ledgerLineId,
            String category,
            long amountMinor,
            long baselineMedianMinor,
            double modifiedZScore,
            AnomalySeverity severity,
            String explanation,
            Instant occurredAt
    ) {
    }

    public record AccountAnalyticsResponse(
            UUID accountId,
            String accountNumber,
            String currency,
            Instant computedAt,
            List<HistoricalBalancePoint> historicalSeries,
            List<ForecastPoint> forecastSeries,
            List<RecurringBillDto> recurringBills,
            List<SpendAnomalyDto> anomalies
    ) {
    }

    public record StatementLineDto(
            UUID lineId,
            UUID journalEntryId,
            String referenceType,
            String description,
            LedgerDirection direction,
            long amountMinor,
            long balanceAfterMinor,
            Instant createdAt
    ) {
    }

    public record MonthlyStatementResponse(
            UUID accountId,
            String accountNumber,
            String currency,
            int year,
            int month,
            long openingBalanceMinor,
            long closingBalanceMinor,
            long totalCreditsMinor,
            long totalDebitsMinor,
            List<StatementLineDto> lines
    ) {
    }

    public record SettlementLegDto(
            UUID lineId,
            String accountNumber,
            AccountCategory accountCategory,
            LedgerDirection direction,
            long amountMinor,
            String currency,
            long balanceAfterMinor
    ) {
    }

    public record SettlementDrawerResponse(
            UUID journalEntryId,
            String referenceType,
            UUID referenceId,
            String description,
            UUID reversesEntryId,
            Instant createdAt,
            List<SettlementLegDto> legs
    ) {
    }
}
