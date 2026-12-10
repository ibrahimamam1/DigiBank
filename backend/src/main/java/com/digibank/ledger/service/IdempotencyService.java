package com.digibank.ledger.service;

import com.digibank.identity.security.JwtService;
import com.digibank.ledger.domain.IdempotencyKey;
import com.digibank.ledger.domain.IdempotencyStatus;
import com.digibank.ledger.repository.IdempotencyKeyRepository;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Enforces PostgreSQL-backed idempotency across mutating financial endpoints.
 * Commits COMPLETED responses in the same ACID transaction as the ledger mutation.
 */
@Service
public class IdempotencyService {

    private final IdempotencyKeyRepository repository;
    private final JdbcTemplate jdbcTemplate;
    private final JsonMapper jsonMapper;
    private final TransactionTemplate requiresNewTx;
    private final TransactionTemplate requiredTx;

    public IdempotencyService(
            IdempotencyKeyRepository repository,
            JdbcTemplate jdbcTemplate,
            JsonMapper jsonMapper,
            PlatformTransactionManager transactionManager
    ) {
        this.repository = repository;
        this.jdbcTemplate = jdbcTemplate;
        this.jsonMapper = jsonMapper;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.requiredTx = new TransactionTemplate(transactionManager);
        this.requiredTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
    }

    public record IdempotentResult<T>(int httpStatus, T body, boolean replayed) {
    }

    public <T> IdempotentResult<T> execute(
            UUID userId,
            String endpoint,
            String idempotencyKey,
            Object canonicalPayload,
            int successHttpStatus,
            Class<T> responseType,
            Supplier<T> action
    ) {
        return executeWithPreLock(
                userId,
                endpoint,
                idempotencyKey,
                canonicalPayload,
                successHttpStatus,
                responseType,
                () -> null,
                ignored -> action.get()
        );
    }

    public <P, T> IdempotentResult<T> executeWithPreLock(
            UUID userId,
            String endpoint,
            String idempotencyKey,
            Object canonicalPayload,
            int successHttpStatus,
            Class<T> responseType,
            Supplier<P> preLockStep,
            Function<P, T> transactionalAction
    ) {
        if (idempotencyKey == null || idempotencyKey.isBlank() || idempotencyKey.length() > 128) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Valid Idempotency-Key header is required");
        }
        String trimmedKey = idempotencyKey.trim();
        String requestHash = hashPayload(canonicalPayload);

        ClaimOutcome claim = requiresNewTx.execute(status -> claimOrInspect(userId, endpoint, trimmedKey, requestHash));
        if (claim == null) {
            throw new IllegalStateException("Unexpected null idempotency claim");
        }

        if (claim.replayRecord() != null) {
            IdempotencyKey completed = claim.replayRecord();
            T replayedBody = deserialize(completed.getResponseBody(), responseType);
            int code = completed.getHttpStatus() != null ? completed.getHttpStatus() : successHttpStatus;
            return new IdempotentResult<>(code, replayedBody, true);
        }

        try {
            P preLockResult = preLockStep.get();
            return requiredTx.execute(status -> {
                T result = transactionalAction.apply(preLockResult);
                String serialized = serialize(result);
                jdbcTemplate.update(
                        """
                        UPDATE idempotency_keys
                        SET status = 'COMPLETED', http_status = ?, response_body = ?, updated_at = NOW()
                        WHERE id = ?
                        """,
                        successHttpStatus,
                        serialized,
                        claim.recordId()
                );
                return new IdempotentResult<>(successHttpStatus, result, false);
            });
        } catch (RuntimeException ex) {
            markFailedSafely(claim.recordId());
            throw ex;
        }
    }

    private ClaimOutcome claimOrInspect(UUID userId, String endpoint, String key, String requestHash) {
        UUID newId = UUID.randomUUID();
        int inserted = jdbcTemplate.update(
                """
                INSERT INTO idempotency_keys (
                    id, user_id, endpoint, idempotency_key, request_hash, status, created_at, updated_at
                ) VALUES (?, ?, ?, ?, ?, 'IN_PROGRESS', NOW(), NOW())
                ON CONFLICT (user_id, endpoint, idempotency_key) DO NOTHING
                """,
                newId,
                userId,
                endpoint,
                key,
                requestHash
        );
        if (inserted == 1) {
            return new ClaimOutcome(newId, null);
        }

        IdempotencyKey existing = repository.findByUserIdAndEndpointAndIdempotencyKey(userId, endpoint, key)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Concurrent idempotency conflict"));

        if (!existing.getRequestHash().equals(requestHash)) {
            throw new ResponseStatusException(
                    HttpStatus.UNPROCESSABLE_CONTENT,
                    "Idempotency-Key reused with different request payload"
            );
        }
        if (existing.getStatus() == IdempotencyStatus.COMPLETED) {
            return new ClaimOutcome(existing.getId(), existing);
        }
        if (existing.getStatus() == IdempotencyStatus.IN_PROGRESS) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Request with this Idempotency-Key is currently in progress"
            );
        }

        int reclaimed = jdbcTemplate.update(
                """
                UPDATE idempotency_keys
                SET status = 'IN_PROGRESS', updated_at = NOW()
                WHERE id = ? AND status = 'FAILED'
                """,
                existing.getId()
        );
        if (reclaimed == 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT,
                    "Request with this Idempotency-Key is currently in progress"
            );
        }
        return new ClaimOutcome(existing.getId(), null);
    }

    private void markFailedSafely(UUID recordId) {
        try {
            requiresNewTx.executeWithoutResult(status -> jdbcTemplate.update(
                    """
                    UPDATE idempotency_keys
                    SET status = 'FAILED', updated_at = NOW()
                    WHERE id = ? AND status = 'IN_PROGRESS'
                    """,
                    recordId
            ));
        } catch (RuntimeException ignored) {
            // Best-effort cleanup so original domain exception propagates intact
        }
    }

    private String hashPayload(Object canonicalPayload) {
        return JwtService.sha256Hex(serialize(canonicalPayload));
    }

    private String serialize(Object value) {
        return jsonMapper.writeValueAsString(value);
    }

    private <T> T deserialize(String json, Class<T> type) {
        return jsonMapper.readValue(json, type);
    }

    private record ClaimOutcome(UUID recordId, IdempotencyKey replayRecord) {
    }
}
