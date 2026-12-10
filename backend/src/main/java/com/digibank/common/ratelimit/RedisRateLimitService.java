package com.digibank.common.ratelimit;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Atomic Redis sorted-set sliding-window rate limiter with an in-JVM fallback when Redis is unavailable.
 */
@Service
public class RedisRateLimitService {

    private static final Logger LOG = LoggerFactory.getLogger(RedisRateLimitService.class);

    private static final DefaultRedisScript<Long> SLIDING_WINDOW_SCRIPT = new DefaultRedisScript<>(
            """
            local key = KEYS[1]
            local nowMs = tonumber(ARGV[1])
            local windowMs = tonumber(ARGV[2])
            local limit = tonumber(ARGV[3])
            local member = ARGV[4]

            redis.call('ZREMRANGEBYSCORE', key, '-inf', nowMs - windowMs)
            local count = redis.call('ZCARD', key)
            if count >= limit then
                redis.call('PEXPIRE', key, windowMs)
                return 0
            end
            redis.call('ZADD', key, nowMs, member)
            redis.call('PEXPIRE', key, windowMs)
            return 1
            """,
            Long.class
    );

    private final StringRedisTemplate redisTemplate;
    private final Map<String, Deque<Long>> localFallbackBuckets = new ConcurrentHashMap<>();

    public RedisRateLimitService(StringRedisTemplate redisTemplate) {
        this.redisTemplate = redisTemplate;
    }

    /**
     * Enforces at most {@code maxRequests} inside {@code windowSeconds} for the given bucket key.
     */
    public void checkLimit(String bucketKey, int maxRequests, long windowSeconds) {
        long nowMs = System.currentTimeMillis();
        long windowMs = windowSeconds * 1000L;
        String member = nowMs + ":" + UUID.randomUUID();
        try {
            Long allowed = redisTemplate.execute(
                    SLIDING_WINDOW_SCRIPT,
                    List.of("ratelimit:" + bucketKey),
                    String.valueOf(nowMs),
                    String.valueOf(windowMs),
                    String.valueOf(maxRequests),
                    member
            );
            if (allowed == null || allowed == 0L) {
                throw new RateLimitExceededException("Rate limit exceeded; please retry shortly.");
            }
        } catch (RateLimitExceededException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            LOG.warn("Redis rate limiter unavailable ({}); enforcing local sliding window", ex.getMessage());
            checkLocalLimit(bucketKey, maxRequests, nowMs, windowMs);
        }
    }

    private void checkLocalLimit(String bucketKey, int maxRequests, long nowMs, long windowMs) {
        Deque<Long> timestamps = localFallbackBuckets.computeIfAbsent(bucketKey, ignored -> new ArrayDeque<>());
        synchronized (timestamps) {
            while (!timestamps.isEmpty() && timestamps.peekFirst() < nowMs - windowMs) {
                timestamps.pollFirst();
            }
            if (timestamps.size() >= maxRequests) {
                throw new RateLimitExceededException("Rate limit exceeded; please retry shortly.");
            }
            timestamps.addLast(nowMs);
        }
    }
}
