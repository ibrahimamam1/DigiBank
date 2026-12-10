package com.digibank.risk.service;

import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Computes and updates real-time sliding-window velocity features in Redis using atomic Lua scripts.
 */
@Service
public class VelocityService {

    private static final Logger LOG = LoggerFactory.getLogger(VelocityService.class);

    @SuppressWarnings("rawtypes")
    private static final DefaultRedisScript<List> READ_VELOCITY_SCRIPT;

    private static final DefaultRedisScript<Long> RECORD_COMMITTED_SCRIPT;

    static {
        READ_VELOCITY_SCRIPT = new DefaultRedisScript<>();
        READ_VELOCITY_SCRIPT.setResultType(List.class);
        READ_VELOCITY_SCRIPT.setScriptText("""
                local txKey = KEYS[1]
                local knownKey = KEYS[2]
                local beneKey = KEYS[3]
                local nowMs = tonumber(ARGV[1])
                local recipient = ARGV[2]

                local cutoff24h = nowMs - 86400000
                local cutoff1h = nowMs - 3600000
                local cutoff10m = nowMs - 600000

                redis.call('ZREMRANGEBYSCORE', txKey, '-inf', cutoff24h)
                redis.call('ZREMRANGEBYSCORE', beneKey, '-inf', cutoff24h)

                local entries = redis.call('ZRANGE', txKey, 0, -1, 'WITHSCORES')
                local c10m, c1h, c24h = 0, 0, 0
                local s10m, s1h, s24h = 0, 0, 0
                for i = 1, #entries, 2 do
                    local member = entries[i]
                    local score = tonumber(entries[i + 1])
                    local colonPos = string.find(member, ':', 1, true)
                    local amt = 0
                    if colonPos then
                        amt = tonumber(string.sub(member, colonPos + 1)) or 0
                    end
                    c24h = c24h + 1
                    s24h = s24h + amt
                    if score >= cutoff1h then
                        c1h = c1h + 1
                        s1h = s1h + amt
                    end
                    if score >= cutoff10m then
                        c10m = c10m + 1
                        s10m = s10m + amt
                    end
                end

                local isKnown = redis.call('SISMEMBER', knownKey, recipient)
                local isNew = 1
                if isKnown == 1 then
                    isNew = 0
                end
                local fanIn = redis.call('ZCARD', beneKey)
                return {c10m, c1h, c24h, s10m, s1h, s24h, isNew, fanIn}
                """);

        RECORD_COMMITTED_SCRIPT = new DefaultRedisScript<>();
        RECORD_COMMITTED_SCRIPT.setResultType(Long.class);
        RECORD_COMMITTED_SCRIPT.setScriptText("""
                local txKey = KEYS[1]
                local knownKey = KEYS[2]
                local beneKey = KEYS[3]
                local nowMs = tonumber(ARGV[1])
                local txMember = ARGV[2]
                local recipient = ARGV[3]
                local sender = ARGV[4]

                redis.call('ZADD', txKey, nowMs, txMember)
                redis.call('PEXPIRE', txKey, 86400000)
                redis.call('SADD', knownKey, recipient)
                redis.call('PEXPIRE', knownKey, 7776000000)
                redis.call('ZADD', beneKey, nowMs, sender)
                redis.call('PEXPIRE', beneKey, 86400000)
                return 1
                """);
    }

    private final StringRedisTemplate redisTemplate;

    public VelocityService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    public record VelocitySnapshot(
            long txCount10m,
            long txCount1h,
            long txCount24h,
            long outflow10mMinor,
            long outflow1hMinor,
            long outflow24hMinor,
            boolean newBeneficiary,
            long beneficiaryFanIn24h,
            boolean redisAvailable
    ) {
        public static VelocitySnapshot degraded() {
            return new VelocitySnapshot(0L, 0L, 0L, 0L, 0L, 0L, true, 0L, false);
        }
    }

    public VelocitySnapshot readVelocity(UUID sourceAccountId, UUID recipientAccountId, long nowMs) {
        try {
            @SuppressWarnings("unchecked")
            List<Object> raw = redisTemplate.execute(
                    READ_VELOCITY_SCRIPT,
                    List.of(
                            txKey(sourceAccountId),
                            knownBeneKey(sourceAccountId),
                            beneSendersKey(recipientAccountId)
                    ),
                    String.valueOf(nowMs),
                    recipientAccountId.toString()
            );
            if (raw == null || raw.size() < 8) {
                return VelocitySnapshot.degraded();
            }
            return new VelocitySnapshot(
                    toLong(raw.get(0)),
                    toLong(raw.get(1)),
                    toLong(raw.get(2)),
                    toLong(raw.get(3)),
                    toLong(raw.get(4)),
                    toLong(raw.get(5)),
                    toLong(raw.get(6)) == 1L,
                    toLong(raw.get(7)),
                    true
            );
        } catch (RuntimeException ex) {
            LOG.warn("Redis velocity read failed; returning degraded snapshot: {}", ex.getMessage());
            return VelocitySnapshot.degraded();
        }
    }

    public void recordCommittedTransfer(
            UUID sourceAccountId,
            UUID recipientAccountId,
            UUID transferId,
            long amountMinor,
            long occurredAtMs
    ) {
        try {
            redisTemplate.execute(
                    RECORD_COMMITTED_SCRIPT,
                    List.of(
                            txKey(sourceAccountId),
                            knownBeneKey(sourceAccountId),
                            beneSendersKey(recipientAccountId)
                    ),
                    String.valueOf(occurredAtMs),
                    transferId + ":" + amountMinor,
                    recipientAccountId.toString(),
                    sourceAccountId.toString()
            );
        } catch (RuntimeException ex) {
            LOG.warn("Redis velocity update skipped after connection error: {}", ex.getMessage());
        }
    }

    private static long toLong(Object val) {
        if (val instanceof Number number) {
            return number.longValue();
        }
        return Long.parseLong(String.valueOf(val));
    }

    private static String txKey(UUID sourceAccountId) {
        return "vel:acct:" + sourceAccountId + ":tx";
    }

    private static String knownBeneKey(UUID sourceAccountId) {
        return "vel:acct:" + sourceAccountId + ":known_benes";
    }

    private static String beneSendersKey(UUID recipientAccountId) {
        return "vel:bene:" + recipientAccountId + ":senders";
    }
}
