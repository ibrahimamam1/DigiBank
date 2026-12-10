package com.digibank.events.service;

import com.digibank.events.domain.OutboxEvent;
import com.digibank.events.repository.OutboxEventRepository;
import com.digibank.risk.service.VelocityService;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Polls unpublished {@code outbox_events} via {@code SKIP LOCKED}, updates Redis velocity windows
 * idempotently, and fans out live notifications via Redis Pub/Sub.
 */
@Service
public class OutboxRelayService {

    private static final Logger LOG = LoggerFactory.getLogger(OutboxRelayService.class);
    private static final int BATCH_SIZE = 50;

    private final OutboxEventRepository outboxEventRepository;
    private final VelocityService velocityService;
    private final SseBrokerService sseBrokerService;
    private final StringRedisTemplate redisTemplate;
    private final JsonMapper jsonMapper;

    public OutboxRelayService(
            OutboxEventRepository outboxEventRepository,
            VelocityService velocityService,
            SseBrokerService sseBrokerService,
            StringRedisTemplate redisTemplate,
            JsonMapper jsonMapper
    ) {
        this.outboxEventRepository = outboxEventRepository;
        this.velocityService = velocityService;
        this.sseBrokerService = sseBrokerService;
        this.redisTemplate = redisTemplate;
        this.jsonMapper = jsonMapper;
    }

    @Scheduled(fixedDelay = 300)
    @Transactional
    public int relayPendingEvents() {
        List<OutboxEvent> batch = outboxEventRepository.claimNextBatch(BATCH_SIZE);
        if (batch.isEmpty()) {
            return 0;
        }

        int published = 0;
        Instant now = Instant.now();
        for (OutboxEvent event : batch) {
            try {
                dispatchEvent(event);
                event.markPublished(now);
                published++;
            } catch (RuntimeException ex) {
                event.incrementRetry();
                LOG.warn("Failed to relay outbox event {} (attempt {}): {}",
                        event.getId(), event.getRetryCount(), ex.getMessage());
            }
        }
        outboxEventRepository.saveAll(batch);
        return published;
    }

    private void dispatchEvent(OutboxEvent event) {
        String dedupKey = "outbox:dedup:" + event.getId();
        boolean firstDelivery = true;
        try {
            Boolean absent = redisTemplate.opsForValue().setIfAbsent(dedupKey, "1", Duration.ofHours(24));
            firstDelivery = Boolean.TRUE.equals(absent);
        } catch (RuntimeException ex) {
            LOG.warn("Redis outbox dedup unavailable ({}); proceeding with local fan-out", ex.getMessage());
        }

        Map<String, Object> payload = event.getPayload();
        if (firstDelivery && "TransferPosted".equals(event.getEventType())) {
            UUID sourceAccountId = UUID.fromString(String.valueOf(payload.get("sourceAccountId")));
            UUID recipientAccountId = UUID.fromString(String.valueOf(payload.get("recipientAccountId")));
            UUID transferId = UUID.fromString(String.valueOf(payload.get("transferId")));
            long amountMinor = ((Number) payload.get("amountMinor")).longValue();
            long occurredAtMs = event.getCreatedAt().toEpochMilli();
            velocityService.recordCommittedTransfer(
                    sourceAccountId,
                    recipientAccountId,
                    transferId,
                    amountMinor,
                    occurredAtMs
            );
        }

        String envelopeJson = jsonMapper.writeValueAsString(Map.of(
                "eventId", event.getId().toString(),
                "eventType", event.getEventType(),
                "aggregateType", event.getAggregateType(),
                "aggregateId", event.getAggregateId().toString(),
                "correlationId", event.getCorrelationId(),
                "occurredAt", event.getCreatedAt().toString(),
                "payload", payload
        ));

        publishUserChannel(payload.get("initiatorUserId"), envelopeJson);
        publishUserChannel(payload.get("recipientUserId"), envelopeJson);

        if ("ComplianceCaseCreated".equals(event.getEventType())
                || "ComplianceCaseResolved".equals(event.getEventType())
                || "TransferHeld".equals(event.getEventType())) {
            publishChannel(SseBrokerService.COMPLIANCE_CHANNEL, envelopeJson);
        }
    }

    private void publishUserChannel(Object userIdObj, String envelopeJson) {
        if (userIdObj == null) {
            return;
        }
        String userIdStr = String.valueOf(userIdObj);
        if (!userIdStr.isBlank()) {
            publishChannel(SseBrokerService.USER_CHANNEL_PREFIX + userIdStr, envelopeJson);
        }
    }

    private void publishChannel(String channel, String envelopeJson) {
        try {
            redisTemplate.convertAndSend(channel, envelopeJson);
        } catch (RuntimeException ex) {
            LOG.warn("Redis Pub/Sub send failed for {}; falling back to local SSE delivery", channel);
            sseBrokerService.deliverLocal(channel, envelopeJson);
        }
    }
}
