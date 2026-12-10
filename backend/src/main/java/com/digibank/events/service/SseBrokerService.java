package com.digibank.events.service;

import com.digibank.identity.domain.UserRole;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * Bridges Redis Pub/Sub domain notifications to connected Customer and Compliance SSE streams.
 */
@Service
public class SseBrokerService implements MessageListener {

    public static final String USER_CHANNEL_PREFIX = "digibank:events:user:";
    public static final String COMPLIANCE_CHANNEL = "digibank:events:compliance";

    private final Map<UUID, CopyOnWriteArrayList<SseEmitter>> userEmitters = new ConcurrentHashMap<>();
    private final List<SseEmitter> complianceEmitters = new CopyOnWriteArrayList<>();

    public SseEmitter register(UUID userId, UserRole role) {
        SseEmitter emitter = new SseEmitter(0L);
        userEmitters.computeIfAbsent(userId, ignored -> new CopyOnWriteArrayList<>()).add(emitter);
        boolean isCompliance = role == UserRole.COMPLIANCE_OFFICER || role == UserRole.ADMIN;
        if (isCompliance) {
            complianceEmitters.add(emitter);
        }

        Runnable cleanup = () -> removeEmitter(userId, isCompliance, emitter);
        emitter.onCompletion(cleanup);
        emitter.onTimeout(cleanup);
        emitter.onError(ex -> cleanup.run());

        try {
            emitter.send(SseEmitter.event()
                    .name("connected")
                    .data(Map.of("timestamp", Instant.now().toString(), "role", role.name())));
        } catch (IOException ex) {
            cleanup.run();
        }
        return emitter;
    }

    @Override
    public void onMessage(Message message, byte[] pattern) {
        String channel = new String(message.getChannel(), StandardCharsets.UTF_8);
        String body = new String(message.getBody(), StandardCharsets.UTF_8);
        deliverLocal(channel, body);
    }

    /**
     * Dispatches a serialized domain event directly to connected SSE clients on this instance.
     */
    public void deliverLocal(String channel, String body) {
        if (COMPLIANCE_CHANNEL.equals(channel)) {
            broadcast(complianceEmitters, "domain-event", body);
            return;
        }
        if (channel.startsWith(USER_CHANNEL_PREFIX)) {
            String rawUserId = channel.substring(USER_CHANNEL_PREFIX.length());
            try {
                UUID userId = UUID.fromString(rawUserId);
                List<SseEmitter> targets = userEmitters.get(userId);
                if (targets != null) {
                    broadcast(targets, "domain-event", body);
                }
            } catch (IllegalArgumentException ignored) {
                // Ignore malformed channel suffix
            }
        }
    }

    @Scheduled(fixedDelay = 25_000)
    public void sendHeartbeats() {
        String payload = "{\"ts\":\"" + Instant.now() + "\"}";
        userEmitters.values().forEach(list -> broadcast(list, "heartbeat", payload));
        broadcast(complianceEmitters, "heartbeat", payload);
    }

    private void broadcast(List<SseEmitter> targets, String eventName, String jsonData) {
        for (SseEmitter emitter : targets) {
            try {
                emitter.send(SseEmitter.event().name(eventName).data(jsonData));
            } catch (IOException | IllegalStateException ex) {
                targets.remove(emitter);
            }
        }
    }

    private void removeEmitter(UUID userId, boolean isCompliance, SseEmitter emitter) {
        List<SseEmitter> list = userEmitters.get(userId);
        if (list != null) {
            list.remove(emitter);
            if (list.isEmpty()) {
                userEmitters.remove(userId, list);
            }
        }
        if (isCompliance) {
            complianceEmitters.remove(emitter);
        }
    }
}
