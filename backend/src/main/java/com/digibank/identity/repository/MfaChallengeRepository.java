package com.digibank.identity.repository;

import com.digibank.identity.domain.MfaChallenge;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Persistence gateway for {@link MfaChallenge} step-up verifications.
 */
public interface MfaChallengeRepository extends JpaRepository<MfaChallenge, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT m FROM MfaChallenge m WHERE m.id = :id")
    Optional<MfaChallenge> findByIdForUpdate(@Param("id") UUID id);

    Optional<MfaChallenge> findByTransferId(UUID transferId);
}
