package com.digibank.events.service;

import com.digibank.common.web.CorrelationIdFilter;
import com.digibank.events.domain.OutboxEvent;
import com.digibank.events.repository.OutboxEventRepository;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Persists domain events into {@code outbox_events} within the caller's ACID transaction.
 */
@Service
public class OutboxService {

    private final OutboxEventRepository outboxEventRepository;

    public OutboxService(OutboxEventRepository outboxEventRepository) {
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional(propagation = Propagation.REQUIRED)
    public OutboxEvent enqueue(
            String aggregateType,
            UUID aggregateId,
            String eventType,
            Map<String, Object> payload
    ) {
        OutboxEvent event = new OutboxEvent(
                UUID.randomUUID(),
                aggregateType,
                aggregateId,
                eventType,
                payload,
                CorrelationIdFilter.currentCorrelationId()
        );
        return outboxEventRepository.save(event);
    }
}
