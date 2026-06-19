# Architecture Overview

This document describes the overall shape of the system and the principles that
guide every phase. Read this first, then the per-phase docs.

## The big picture (end state)

```
                  ┌─────────────┐
                  │   Browser   │  React SPA
                  └──────┬──────┘
                         │ HTTPS
                  ┌──────▼──────┐
                  │   Ingress   │  (Phase 6: k8s ingress / load balancer)
                  └──────┬──────┘
                         │
                  ┌──────▼───────────────────────────┐
                  │      Spring Boot backend          │
                  │  ┌─────────────────────────────┐  │
                  │  │ Controller → Service → Repo │  │  layered architecture
                  │  └─────────────────────────────┘  │
                  │  filters: auth (P4), rate-limit   │
                  │           (P4), idempotency (P2)  │
                  └───┬───────┬────────┬───────┬──────┘
                      │       │        │       │
            ┌─────────▼─┐ ┌───▼───┐ ┌──▼───┐ ┌─▼─────┐
            │ Postgres  │ │ Redis │ │Kafka │ │Mongo  │
            │ (orders,  │ │(cache,│ │(events│ │(read  │
            │ inventory)│ │ locks)│ │ P3)  │ │models)│
            └───────────┘ └───────┘ └──────┘ └───────┘
                                       │
                         observability │ (P5)
                  ┌────────────────────▼─────────────────────┐
                  │ Prometheus+Grafana (metrics)              │
                  │ Elasticsearch+Kibana (logs)               │
                  └───────────────────────────────────────────┘
```

In Phase 1 only the browser → backend → Postgres path exists. Everything else
is added in later phases, but the code is structured so those additions slot in
without rewrites.

## Layered architecture

Each domain (`product`, `order`, `inventory`) follows the same vertical layering:

```
Controller   HTTP concerns only: routing, status codes, (de)serialization
    │         validates request DTOs with @Valid
    ▼
Service      Business logic + transaction boundaries (@Transactional)
    │         the only layer allowed to orchestrate multiple repositories
    ▼
Repository   Data access (Spring Data JPA). No business logic.
    │
    ▼
Entity / DB  JPA entities mapped to tables managed by Flyway
```

**Why this matters:** keeping transaction boundaries in the service layer (not
the controller, not the repository) is what makes "all-or-nothing" operations
like order placement correct. The controller stays thin and testable; the
repository stays dumb and reusable.

## Key principles carried through every phase

1. **DTOs at the boundary.** We never serialize JPA entities directly. Request
   and response shapes are explicit records, decoupled from the DB schema.

2. **Flyway owns the schema.** Hibernate is set to `ddl-auto: validate` — it
   will refuse to start if the code and schema disagree, but it never mutates
   the database. All schema changes are ordered, versioned SQL files.

3. **Real dependencies in tests.** Integration tests run against a real Postgres
   via Testcontainers, not H2 or mocks. Mocked databases hide migration and
   locking bugs that only appear against the real engine.

4. **Concurrency is designed, not hoped for.** Phase 1 already uses two locking
   strategies (see below). Later phases layer distributed coordination on top.

5. **Observability hooks from day one.** Actuator + Prometheus endpoint are
   enabled in Phase 1 even though Grafana arrives in Phase 5.

## Concurrency control strategies (introduced progressively)

| Strategy | Where | Protects against |
|----------|-------|------------------|
| Optimistic locking (`@Version`) | products, orders | lost updates under low contention |
| Pessimistic locking (`SELECT … FOR UPDATE`) | inventory decrement | overselling under high contention |
| Distributed lock (Redis) | Phase 2 | coordination across multiple service instances that share a DB or an external resource |

## Data ownership

| Store | Owns | Why |
|-------|------|-----|
| PostgreSQL | orders, order_items, products, inventory | strong consistency, transactions, foreign keys |
| Redis (P2) | cache entries, idempotency keys, locks | speed, TTL semantics, atomic ops |
| Kafka (P3) | the event log | durable, replayable stream of domain events |
| MongoDB (P3) | denormalized read models / order history | flexible document shape, read scaling |

This "polyglot persistence" — using the right store for each job — is a core
production pattern. The trade-off is operational complexity, which is exactly
what Phases 5 and 6 teach you to manage.
