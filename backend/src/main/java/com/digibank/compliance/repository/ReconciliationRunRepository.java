package com.digibank.compliance.repository;

import com.digibank.compliance.domain.ReconciliationRun;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link ReconciliationRun} health snapshots.
 */
public interface ReconciliationRunRepository extends JpaRepository<ReconciliationRun, UUID> {

    Optional<ReconciliationRun> findFirstByOrderByExecutedAtDesc();

    List<ReconciliationRun> findTop20ByOrderByExecutedAtDesc();
}
