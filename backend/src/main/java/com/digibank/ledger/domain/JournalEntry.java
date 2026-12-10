package com.digibank.ledger.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

/**
 * Immutable accounting header grouping balanced {@link LedgerLine} entries.
 */
@Entity
@Table(name = "journal_entries")
public class JournalEntry {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "reference_type", nullable = false, length = 32, updatable = false)
    private String referenceType;

    @Column(name = "reference_id", updatable = false)
    private UUID referenceId;

    @Column(name = "description", nullable = false, length = 255, updatable = false)
    private String description;

    @Column(name = "reverses_entry_id", updatable = false)
    private UUID reversesEntryId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    protected JournalEntry() {
    }

    public JournalEntry(
            UUID id,
            String referenceType,
            UUID referenceId,
            String description,
            UUID reversesEntryId,
            Instant createdAt
    ) {
        this.id = id;
        this.referenceType = referenceType;
        this.referenceId = referenceId;
        this.description = description;
        this.reversesEntryId = reversesEntryId;
        this.createdAt = createdAt;
    }

    public UUID getId() {
        return id;
    }

    public String getReferenceType() {
        return referenceType;
    }

    public UUID getReferenceId() {
        return referenceId;
    }

    public String getDescription() {
        return description;
    }

    public UUID getReversesEntryId() {
        return reversesEntryId;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
