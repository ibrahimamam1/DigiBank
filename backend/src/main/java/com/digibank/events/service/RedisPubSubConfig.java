package com.digibank.events.service;

import java.util.concurrent.atomic.AtomicBoolean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Subscribes this backend instance to Redis Pub/Sub user and compliance event channels,
 * retrying transiently unavailable Redis connections in the background rather than aborting boot.
 */
@Configuration
public class RedisPubSubConfig {

    private static final Logger LOG = LoggerFactory.getLogger(RedisPubSubConfig.class);

    @Bean
    public RedisMessageListenerContainer redisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            SseBrokerService sseBrokerService
    ) {
        RedisMessageListenerContainer container = new ResilientRedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(sseBrokerService, new PatternTopic("digibank:events:*"));
        return container;
    }

    private static final class ResilientRedisMessageListenerContainer extends RedisMessageListenerContainer {

        private final AtomicBoolean retryActive = new AtomicBoolean(false);
        private volatile boolean stopping;

        @Override
        public void start() {
            stopping = false;
            try {
                super.start();
            } catch (RuntimeException ex) {
                LOG.warn("Redis Pub/Sub listener deferred after connect failure: {}", ex.getMessage());
                scheduleRetry();
            }
        }

        @Override
        public void stop() {
            stopping = true;
            super.stop();
        }

        private void scheduleRetry() {
            if (!retryActive.compareAndSet(false, true)) {
                return;
            }
            Thread.ofVirtual().name("redis-pubsub-retry").start(() -> {
                try {
                    while (!stopping && !isRunning()) {
                        Thread.sleep(5_000L);
                        if (stopping || isRunning()) {
                            return;
                        }
                        try {
                            super.start();
                            LOG.info("Redis Pub/Sub listener connected after background retry.");
                            return;
                        } catch (RuntimeException retryEx) {
                            LOG.debug("Redis Pub/Sub reconnect attempt failed: {}", retryEx.getMessage());
                        }
                    }
                } catch (InterruptedException ignored) {
                    Thread.currentThread().interrupt();
                } finally {
                    retryActive.set(false);
                }
            });
        }
    }
}
