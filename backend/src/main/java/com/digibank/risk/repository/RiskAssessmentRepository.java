package com.digibank.risk.repository;

import com.digibank.risk.domain.RiskAssessment;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for historical {@link RiskAssessment} snapshots.
 */
public interface RiskAssessmentRepository extends JpaRepository<RiskAssessment, UUID> {

    Optional<RiskAssessment> findByTransferId(UUID transferId);

    List<RiskAssessment> findTop500ByOrderByCreatedAtDesc();
}
