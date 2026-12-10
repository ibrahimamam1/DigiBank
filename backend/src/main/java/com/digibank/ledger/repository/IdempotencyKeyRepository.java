package com.digibank.ledger.repository;

import com.digibank.ledger.domain.IdempotencyKey;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Persistence gateway for PostgreSQL-backed {@link IdempotencyKey} records.
 */
public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, UUID> {

    Optional<IdempotencyKey> findByUserIdAndEndpointAndIdempotencyKey(
            UUID userId,
            String endpoint,
            String idempotencyKey
    );
}
