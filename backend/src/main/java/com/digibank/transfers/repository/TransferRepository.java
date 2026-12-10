package com.digibank.transfers.repository;

import com.digibank.transfers.domain.Transfer;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence gateway for {@link Transfer} records.
 */
public interface TransferRepository extends JpaRepository<Transfer, UUID> {

    @Query("""
            SELECT t FROM Transfer t
            WHERE t.initiatorUserId = :userId
            ORDER BY t.createdAt DESC
            """)
    List<Transfer> findRecentByInitiator(@Param("userId") UUID userId, Pageable pageable);

    Optional<Transfer> findByHoldId(UUID holdId);
}
