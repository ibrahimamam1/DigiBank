package com.digibank.analytics.repository;

import com.digibank.analytics.domain.SpendAnomaly;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link SpendAnomaly} alerts.
 */
public interface SpendAnomalyRepository extends JpaRepository<SpendAnomaly, UUID> {

    List<SpendAnomaly> findByAccountIdOrderByOccurredAtDesc(UUID accountId);

    void deleteByAccountId(UUID accountId);
}
