package com.digibank.ledger.repository;

import com.digibank.ledger.domain.JournalEntry;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Append-only persistence gateway for {@link JournalEntry} headers.
 */
public interface JournalEntryRepository extends JpaRepository<JournalEntry, UUID> {
}
