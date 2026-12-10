package com.digibank.analytics.repository;

import com.digibank.analytics.domain.CashflowForecast;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link CashflowForecast} projections.
 */
public interface CashflowForecastRepository extends JpaRepository<CashflowForecast, UUID> {

    List<CashflowForecast> findByAccountIdOrderByForecastDateAsc(UUID accountId);

    void deleteByAccountId(UUID accountId);
}
