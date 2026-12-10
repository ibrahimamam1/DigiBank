package com.digibank.analytics.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Precomputed 30-day projected balance point with p10/p90 confidence interval bounds.
 */
@Entity
@Table(name = "cashflow_forecasts")
public class CashflowForecast {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "account_id", nullable = false, updatable = false)
    private UUID accountId;

    @Column(name = "forecast_date", nullable = false, updatable = false)
    private LocalDate forecastDate;

    @Column(name = "projected_balance_minor", nullable = false)
    private long projectedBalanceMinor;

    @Column(name = "lower_bound_minor", nullable = false)
    private long lowerBoundMinor;

    @Column(name = "upper_bound_minor", nullable = false)
    private long upperBoundMinor;

    @Column(name = "computed_at", nullable = false)
    private Instant computedAt;

    protected CashflowForecast() {
    }

    public CashflowForecast(
            UUID id,
            UUID accountId,
            LocalDate forecastDate,
            long projectedBalanceMinor,
            long lowerBoundMinor,
            long upperBoundMinor
    ) {
        this.id = id;
        this.accountId = accountId;
        this.forecastDate = forecastDate;
        this.projectedBalanceMinor = projectedBalanceMinor;
        this.lowerBoundMinor = lowerBoundMinor;
        this.upperBoundMinor = upperBoundMinor;
        this.computedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public UUID getAccountId() {
        return accountId;
    }

    public LocalDate getForecastDate() {
        return forecastDate;
    }

    public long getProjectedBalanceMinor() {
        return projectedBalanceMinor;
    }

    public long getLowerBoundMinor() {
        return lowerBoundMinor;
    }

    public long getUpperBoundMinor() {
        return upperBoundMinor;
    }

    public Instant getComputedAt() {
        return computedAt;
    }
}
