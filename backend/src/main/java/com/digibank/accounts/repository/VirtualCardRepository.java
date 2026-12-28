package com.digibank.accounts.repository;

import com.digibank.accounts.domain.VirtualCard;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for {@link VirtualCard} entities.
 */
public interface VirtualCardRepository extends JpaRepository<VirtualCard, UUID> {

    List<VirtualCard> findByOwnerUserIdOrderByCreatedAtDesc(UUID ownerUserId);

    Optional<VirtualCard> findByIdAndOwnerUserId(UUID id, UUID ownerUserId);

    List<VirtualCard> findByAccountId(UUID accountId);
}
