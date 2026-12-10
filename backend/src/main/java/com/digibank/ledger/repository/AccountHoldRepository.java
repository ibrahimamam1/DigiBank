package com.digibank.ledger.repository;

import com.digibank.ledger.domain.AccountHold;
import com.digibank.ledger.domain.HoldStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link AccountHold} reservations.
 */
public interface AccountHoldRepository extends JpaRepository<AccountHold, UUID> {

    Optional<AccountHold> findByTransferIdAndStatus(UUID transferId, HoldStatus status);

    List<AccountHold> findByStatusAndExpiresAtBefore(HoldStatus status, Instant cutoff);

    List<AccountHold> findByAccountIdAndStatusOrderByCreatedAtDesc(UUID accountId, HoldStatus status);
}
