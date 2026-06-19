package com.learn.ecommerce.messaging;

import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Consumer-side idempotency for at-least-once Kafka delivery.
 *
 * Kafka (and our outbox relay) can deliver the same event more than once — on
 * rebalance, on retry, on redelivery after a crash. Handlers must therefore be
 * idempotent. This guard records "I've already handled event X" in Redis with a
 * TTL, so a redelivered event is recognized and skipped.
 *
 * Why Redis and not a DB table? It's shared across instances, atomic via
 * SET NX, and a TTL auto-prunes old keys. (A DB "processed_events" table is the
 * stronger, durable alternative when you need audit history; Redis is fine for
 * a dedupe window.)
 *
 * Keyed per consumer-group concern so the same event can be independently
 * processed by the order-processor and the projector.
 */
@Component
@RequiredArgsConstructor
public class ProcessedEventGuard {

    private final StringRedisTemplate redis;

    private static final Duration TTL = Duration.ofDays(3);

    /**
     * @return true if this (consumer, eventId) pair is being seen for the FIRST
     *         time — caller should process. false if already handled — skip.
     */
    public boolean markIfFirst(String consumer, String eventId) {
        String key = "processed:" + consumer + ":" + eventId;
        Boolean first = redis.opsForValue()
                .setIfAbsent(key, "1", TTL.toMillis(), TimeUnit.MILLISECONDS);
        return Boolean.TRUE.equals(first);
    }
}
