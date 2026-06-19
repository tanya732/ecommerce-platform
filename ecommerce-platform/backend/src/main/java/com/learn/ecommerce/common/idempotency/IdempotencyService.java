package com.learn.ecommerce.common.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.SneakyThrows;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * Makes non-idempotent operations (like POST /orders) safe to retry.
 *
 * THE PROBLEM
 *   A client sends "place order". The network drops the response. The client
 *   doesn't know if it worked, so it retries — and now there are two orders.
 *   Mobile clients, payment flows, and webhook receivers all hit this.
 *
 * THE FIX
 *   The client sends a unique `Idempotency-Key` header (a UUID it generates per
 *   logical operation, REUSED across retries of that same operation). The server
 *   keys results on it:
 *     - First time: reserve the key, run the operation, store the response.
 *     - Retry with the same key: return the stored response without re-running.
 *     - Retry while the first is still running: reject with 409 (a duplicate
 *       in-flight request).
 *
 * WHY REDIS
 *   The reservation must be atomic across all instances and needs a TTL (we only
 *   need to dedupe within a reasonable window, e.g. 24h). `SET NX PX` gives us
 *   exactly that in one round trip.
 *
 * STORED STATE (per key)
 *   "IN_PROGRESS"            — reserved, operation running
 *   "DONE:" + <json result>  — completed, cached response
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class IdempotencyService {

    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;

    private static final String PREFIX = "idem:";
    private static final String IN_PROGRESS = "IN_PROGRESS";
    private static final String DONE_PREFIX = "DONE:";
    private static final Duration TTL = Duration.ofHours(24);

    /**
     * Execute {@code operation} at most once per {@code idempotencyKey}.
     *
     * @param resultType the concrete response type, needed to deserialize a
     *                   previously cached result back into an object.
     */
    @SneakyThrows
    public <T> T execute(String idempotencyKey, Class<T> resultType, Supplier<T> operation) {
        String redisKey = PREFIX + idempotencyKey;

        // Try to reserve the key atomically.
        Boolean reserved = redis.opsForValue()
                .setIfAbsent(redisKey, IN_PROGRESS, TTL.toMillis(), TimeUnit.MILLISECONDS);

        if (Boolean.TRUE.equals(reserved)) {
            // We own this key — run the real operation, then cache the result.
            try {
                T result = operation.get();
                String json = objectMapper.writeValueAsString(result);
                redis.opsForValue().set(redisKey, DONE_PREFIX + json, TTL.toMillis(), TimeUnit.MILLISECONDS);
                return result;
            } catch (RuntimeException ex) {
                // Operation failed: free the key so the client can retry cleanly.
                redis.delete(redisKey);
                throw ex;
            }
        }

        // Key already exists — either completed or still running.
        String existing = redis.opsForValue().get(redisKey);
        if (existing != null && existing.startsWith(DONE_PREFIX)) {
            log.debug("Idempotency hit for key {} — returning cached response", idempotencyKey);
            String json = existing.substring(DONE_PREFIX.length());
            return objectMapper.readValue(json, resultType);
        }

        // Still IN_PROGRESS (or just expired between our check). Treat as a
        // concurrent duplicate; the client should retry later.
        throw new DuplicateRequestException(
                "A request with this Idempotency-Key is already being processed");
    }

    public static class DuplicateRequestException extends RuntimeException {
        public DuplicateRequestException(String msg) { super(msg); }
    }
}
