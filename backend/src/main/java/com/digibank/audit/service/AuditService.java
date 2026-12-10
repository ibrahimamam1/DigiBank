package com.digibank.audit.service;

import com.digibank.audit.domain.AuditLog;
import com.digibank.audit.repository.AuditLogRepository;
import com.digibank.common.web.CorrelationIdFilter;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records immutable domain audit events inside the active database transaction.
 */
@Service
public class AuditService {

    private final AuditLogRepository auditLogRepository;

    public AuditService(AuditLogRepository auditLogRepository) {
        this.auditLogRepository = auditLogRepository;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public AuditLog record(
            UUID actorId,
            String actorRole,
            String ipAddress,
            String actionType,
            String entityType,
            String entityId,
            Map<String, Object> beforeState,
            Map<String, Object> afterState
    ) {
        AuditLog entry = new AuditLog(
                UUID.randomUUID(),
                actorId,
                actorRole,
                ipAddress,
                CorrelationIdFilter.currentCorrelationId(),
                actionType,
                entityType,
                entityId,
                beforeState,
                afterState,
                Instant.now()
        );
        return auditLogRepository.save(entry);
    }
}
