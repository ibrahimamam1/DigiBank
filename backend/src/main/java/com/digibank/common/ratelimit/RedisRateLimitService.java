package com.digibank.common.ratelimit;

import java.util.List;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

/**
 * Atomic Redis sorted-set sliding-window rate limiter.
 */
@Service
public class RedisRateLimitService {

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
    }
}
