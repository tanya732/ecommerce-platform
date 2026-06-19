package com.learn.ecommerce.messaging.outbox;

import jakarta.persistence.*;
import lombok.*;

import java.time.Instant;

/**
 * Transactional Outbox row.
 *
 * THE PROBLEM it solves (dual-write problem):
 *   "Save the order to Postgres AND publish an event to Kafka" are two separate
 *   systems. If we save the order then crash before publishing, the event is
 *   lost. If we publish then the DB transaction rolls back, we've announced an
 *   order that doesn't exist. There is no distributed transaction across
 *   Postgres and Kafka here.
 *
 * THE FIX:
 *   In the SAME Postgres transaction that saves the order, we INSERT a row into
 *   this outbox table. Either both commit or neither does — atomic, because
 *   it's one database. A separate poller then reads unpublished rows and ships
 *   them to Kafka, marking them published on success. Kafka publish may be
 *   retried, so delivery is AT-LEAST-ONCE (consumers must be idempotent).
 *
 * Fields:
 *   aggregateType/aggregateId — what this event is about (e.g. "ORDER", 42).
 *   eventType                 — maps to OrderEvents.Type.
 *   payload                   — JSON of the event record.
 *   published / publishedAt   — poller bookkeeping.
 */
@Entity
@Table(name = "outbox_events")
@Getter @Setter
@NoArgsConstructor @AllArgsConstructor @Builder
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false)
    private String eventId; // unique per event; becomes the consumer dedupe key

    @Column(nullable = false)
    private String aggregateType;

    @Column(nullable = false)
    private String aggregateId; // also used as the Kafka partition key

    @Column(nullable = false)
    private String eventType;

    @Column(nullable = false, columnDefinition = "text")
    private String payload;

    @Column(nullable = false)
    private boolean published;

    @Column(nullable = false)
    private Instant createdAt;

    private Instant publishedAt;

    @PrePersist
    void onCreate() {
        if (createdAt == null) createdAt = Instant.now();
    }
}
