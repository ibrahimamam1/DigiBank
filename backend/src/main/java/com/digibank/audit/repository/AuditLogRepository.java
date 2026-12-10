package com.digibank.audit.repository;

import com.digibank.audit.domain.AuditLog;
import com.digibank.audit.domain.AuditLogId;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

/**
 * Repository for reading and appending immutable {@link AuditLog} records.
 */
public interface AuditLogRepository extends JpaRepository<AuditLog, AuditLogId> {

    List<AuditLog> findTop50ByEntityTypeAndEntityIdOrderByCreatedAtDesc(String entityType, String entityId);

    List<AuditLog> findTop50ByActorIdOrderByCreatedAtDesc(UUID actorId);
}
