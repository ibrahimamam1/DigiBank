package com.digibank.compliance.repository;

import com.digibank.compliance.domain.ComplianceCase;
import com.digibank.compliance.domain.ComplianceCaseStatus;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link ComplianceCase} review queue items.
 */
public interface ComplianceCaseRepository extends JpaRepository<ComplianceCase, UUID> {

    List<ComplianceCase> findTop100ByStatusOrderByCreatedAtDesc(ComplianceCaseStatus status);

    List<ComplianceCase> findTop100ByOrderByCreatedAtDesc();

    Optional<ComplianceCase> findByTransferId(UUID transferId);
}
