package com.digibank.risk.repository;

import com.digibank.risk.domain.RiskRule;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for versioned {@link RiskRule} thresholds.
 */
public interface RiskRuleRepository extends JpaRepository<RiskRule, UUID> {

    Optional<RiskRule> findFirstByActiveTrueOrderByRuleVersionDesc();
}
