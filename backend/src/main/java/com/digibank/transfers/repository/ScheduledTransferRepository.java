package com.digibank.transfers.repository;

import com.digibank.transfers.domain.ScheduledTransfer;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence gateway for recurring {@link ScheduledTransfer} definitions.
 */
public interface ScheduledTransferRepository extends JpaRepository<ScheduledTransfer, UUID> {

    List<ScheduledTransfer> findByUserIdOrderByCreatedAtDesc(UUID userId);

    Optional<ScheduledTransfer> findByIdAndUserId(UUID id, UUID userId);

    @Query(
            value = """
                    SELECT * FROM scheduled_transfers
                    WHERE status = 'ACTIVE' AND next_run_at <= :now
                    ORDER BY next_run_at ASC
                    LIMIT :batchSize
                    FOR UPDATE SKIP LOCKED
                    """,
            nativeQuery = true
    )
    List<ScheduledTransfer> claimDueBatch(@Param("now") Instant now, @Param("batchSize") int batchSize);
}
