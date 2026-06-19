package com.learn.ecommerce.common.lock;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/**
 * A minimal Redis distributed lock (the single-node "SET NX" recipe).
 *
 * HOW IT WORKS
 *   acquire: SET <key> <token> NX PX <ttl>
 *     - NX  = only set if the key doesn't exist  → mutual exclusion
 *     - PX  = expire after ttl ms                 → safety net if the holder
 *             crashes without releasing, the lock auto-frees
 *     - token = a random UUID unique to this acquisition
 *
 *   release: a Lua script that deletes the key ONLY if its value still equals
 *     our token. This is the crucial bit: if our work outran the TTL and the
 *     lock already expired and was re-acquired by someone else, we must NOT
 *     delete their lock. Check-and-delete must be atomic, hence Lua (Redis runs
 *     a script as a single, uninterruptible operation).
 *
 * WHEN TO USE THIS vs. the DB pessimistic lock from Phase 1
 *   - The Phase 1 `SELECT ... FOR UPDATE` only coordinates transactions hitting
 *     the same Postgres row. It's perfect for inventory and we keep it.
 *   - A Redis lock coordinates work that ISN'T a single DB row: e.g. "only one
 *     instance may run this scheduled reconciliation", or guarding a call to an
 *     external API that has no transactional story. It works across service
 *     instances that may not even share a database.
 *
 * LIMITATIONS (called out honestly for learning)
 *   - This is single-Redis. If that Redis fails over to a replica that hadn't
 *     yet received the SET, two holders are possible. The Redlock algorithm
 *     across independent nodes addresses this; it's out of scope here.
 *   - Always pick a TTL longer than the worst-case critical section, and keep
 *     critical sections short.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class DistributedLock {

    private final StringRedisTemplate redis;

    // Atomic check-and-release. KEYS[1]=lock key, ARGV[1]=our token.
    private static final DefaultRedisScript<Long> RELEASE_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then " +
            "  return redis.call('del', KEYS[1]) " +
            "else " +
            "  return 0 " +
            "end",
            Long.class);

    /** Run {@code action} while holding the lock; always releases afterward. */
    public <T> T executeLocked(String key, Duration ttl, Supplier<T> action) {
        String token = acquireOrThrow(key, ttl);
        try {
            return action.get();
        } finally {
            release(key, token);
        }
    }

    private String acquireOrThrow(String key, Duration ttl) {
        String token = UUID.randomUUID().toString();
        Boolean ok = redis.opsForValue().setIfAbsent(key, token, ttl.toMillis(), TimeUnit.MILLISECONDS);
        if (!Boolean.TRUE.equals(ok)) {
            throw new LockUnavailableException("Could not acquire lock: " + key);
        }
        log.debug("Acquired lock {} with token {}", key, token);
        return token;
    }

    private void release(String key, String token) {
        Long released = redis.execute(RELEASE_SCRIPT, List.of(key), token);
        if (Long.valueOf(1L).equals(released)) {
            log.debug("Released lock {}", key);
        } else {
            // Either it expired (work outran TTL) or someone else holds it now.
            log.warn("Lock {} not released by us — it may have expired", key);
        }
    }

    public static class LockUnavailableException extends RuntimeException {
        public LockUnavailableException(String msg) { super(msg); }
    }
}
