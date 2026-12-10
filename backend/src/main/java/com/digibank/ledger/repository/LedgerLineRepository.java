package com.digibank.ledger.repository;

import com.digibank.ledger.domain.LedgerLine;
import com.digibank.ledger.domain.LedgerLineId;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

/**
 * Append-only persistence and keyset-cursor query gateway for {@link LedgerLine} rows.
 */
public interface LedgerLineRepository extends JpaRepository<LedgerLine, LedgerLineId> {

    List<LedgerLine> findByJournalEntryIdOrderByCreatedAtAsc(UUID journalEntryId);

    @Query("""
            SELECT l FROM LedgerLine l
            WHERE l.accountId = :accountId
            ORDER BY l.createdAt DESC, l.id DESC
            """)
    List<LedgerLine> findFirstPage(@Param("accountId") UUID accountId, Pageable pageable);

    @Query("""
            SELECT l FROM LedgerLine l
            WHERE l.accountId = :accountId
              AND (l.createdAt < :cursorCreatedAt
                   OR (l.createdAt = :cursorCreatedAt AND l.id < :cursorId))
            ORDER BY l.createdAt DESC, l.id DESC
            """)
    List<LedgerLine> findNextPage(
            @Param("accountId") UUID accountId,
            @Param("cursorCreatedAt") Instant cursorCreatedAt,
            @Param("cursorId") UUID cursorId,
            Pageable pageable
    );
}
