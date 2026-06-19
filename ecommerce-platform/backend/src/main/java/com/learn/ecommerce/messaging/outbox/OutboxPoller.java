package com.learn.ecommerce.messaging.outbox;

import com.learn.ecommerce.common.lock.DistributedLock;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Ships unpublished outbox rows to Kafka — the "relay" half of the
 * transactional outbox pattern (the write-side appends; this drains).
 *
 * RUNS ON A SCHEDULE so publishing is decoupled from request handling: the
 * order POST returns as soon as the DB commits; events flow asynchronously.
 *
 * GUARDED BY A DISTRIBUTED LOCK (from Phase 2): when the service is scaled to
 * N instances, all N would otherwise poll and double-publish. The Redis lock
 * ensures only one instance drains the outbox at a time. This is exactly the
 * "coordinate non-DB work across instances" use case the lock was built for.
 *
 * DELIVERY SEMANTICS: at-least-once. If we publish to Kafka but crash before
 * marking the row published, we'll republish next tick. Consumers dedupe on
 * eventId (ProcessedEventGuard) to make the end-to-end effect exactly-once.
 *
 * The actual batch work lives in OutboxRelay so that @Transactional is applied
 * through the Spring proxy (a self-invoked @Transactional method would not be).
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxPoller {

    private final OutboxRelay outboxRelay;
    private final DistributedLock distributedLock;

    private static final String LOCK_KEY = "lock:outbox-poller";

    @Scheduled(fixedDelayString = "${app.outbox.poll-interval-ms:1000}")
    public void drain() {
        try {
            // The lock TTL must exceed the worst-case batch publish time.
            distributedLock.executeLocked(LOCK_KEY, Duration.ofSeconds(30), () -> {
                outboxRelay.publishBatch();
                return null;
            });
        } catch (DistributedLock.LockUnavailableException e) {
            // Another instance is draining; nothing to do this tick.
            log.trace("Outbox poll skipped — another instance holds the lock");
        }
    }
}
