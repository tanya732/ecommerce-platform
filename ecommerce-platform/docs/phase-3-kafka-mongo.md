# Phase 3 — Kafka + MongoDB: Event-Driven Architecture

**Goal:** stop doing everything inline in the request thread. Introduce
asynchronous, event-driven processing with Kafka, and a separate read model in
MongoDB (CQRS). This is the phase where the system stops being a CRUD app and
starts looking like a distributed system.

Closes the "synchronous everything" gap from Phase 1/2.

## The shape of the flow

```
            ┌──────────────────────── ONE Postgres transaction ───────────────────────┐
POST /orders│ decrement stock (FOR UPDATE) → save Order(PENDING) → INSERT outbox_event │
            └───────────────────────────────────────────────────┬─────────────────────┘
                                                                 │  (returns 201 now)
                          OutboxPoller @Scheduled, guarded by    │
                          a Redis distributed lock (Phase 2)     ▼
                                                        publish to Kafka
                                                     topic "orders.events"
                                                   key = orderId (ordered)
                                                                 │
                       ┌─────────────────────────────────────────┴───────────────────────┐
                       │ group: order-processing                 │ group: order-projection │
                       ▼                                          ▼                         │
            OrderProcessingConsumer                    OrderProjectionConsumer              │
            ORDER_PLACED → confirmOrder():              ORDER_PLACED → upsert OrderView      │
              PENDING→CONFIRMED                          (status PENDING) in MongoDB         │
              + outbox[ORDER_CONFIRMED] ─────┐          ORDER_CONFIRMED → set view CONFIRMED │
                                             │                                              │
                                             └──── back through outbox → Kafka ─────────────┘
```

Two consumer groups = **fan-out**: every event is delivered independently to
the processor and the projector.

## Concept 1 — The dual-write problem & the Transactional Outbox

### The problem
"Save the order to Postgres **and** publish an event to Kafka" touches two
systems with no shared transaction. Any ordering fails:
- Save, then crash before publish → event lost, downstream never learns.
- Publish, then transaction rolls back → you announced an order that doesn't exist.

### The fix: outbox
In the **same** Postgres transaction as the business write, insert a row into
`outbox_events` (see `OutboxAppender`, called from `OrderService.placeOrder`).
One database, one transaction → atomic. A separate relay (`OutboxPoller` →
`OutboxRelay.publishBatch`) reads unpublished rows and ships them to Kafka,
flipping `published = true` on success.

- `V3__outbox.sql` creates the table with a **partial index** on unpublished
  rows so the poller's hot query stays fast as history grows.
- The poller runs on a fixed delay and is wrapped in the **Phase 2 distributed
  lock** so that when you run multiple instances, only one drains the outbox —
  otherwise every instance would republish everything.

### Why `OutboxRelay` is a separate bean
`@Transactional` only works when a method is called **through the Spring proxy**.
The poller calls `outboxRelay.publishBatch()` on an injected bean (proxied) — if
we'd put `publishBatch` inside the poller and called it via `this`, the
transaction annotation would be silently ignored. This is a classic Spring
gotcha and the split exists to demonstrate it.

## Concept 2 — Delivery semantics: at-least-once → effectively-once

The outbox relay gives **at-least-once** delivery: if it publishes to Kafka but
crashes before marking the row published, the event is re-sent next tick. Plus
Kafka itself can redeliver on consumer rebalance.

So **every consumer must be idempotent.** Two mechanisms make that true:

1. **`ProcessedEventGuard`** (Redis `SET NX` keyed by consumer + eventId): the
   first time a consumer sees an eventId it processes; a redelivery is detected
   and skipped. Per-consumer keys so the processor and projector dedupe
   independently.
2. **Idempotent handlers anyway**: `confirmOrder` no-ops if the order isn't
   PENDING; the projection `save` is an upsert. Even if the guard's TTL lapsed,
   reprocessing wouldn't corrupt state. Defense in depth.

> Rule of thumb: in distributed messaging you design for at-least-once and make
> effects idempotent. Exactly-once delivery is largely a myth; exactly-once
> *effect* is achievable and is what you actually want.

## Concept 3 — Manual offset commit

Consumers use `ack-mode: manual` and call `ack.acknowledge()` **only after**
successful processing. If the handler throws or the instance dies mid-work, the
offset isn't advanced, so the event is redelivered (then deduped). Auto-commit
would advance the offset on poll, risking lost events on a crash.

## Concept 4 — Partitioning & ordering

Kafka guarantees order **within a partition**, not across them. We set the
message **key = orderId**, so all events for one order land on the same
partition and are processed in the order they were produced (PLACED before
CONFIRMED). Different orders spread across the 3 partitions (`KafkaConfig`) for
parallel throughput. Key choice = ordering guarantee + load distribution; it's
one of the most important design decisions in a Kafka system.

## Concept 5 — CQRS read model in MongoDB

### Command vs Query
- **Command (write) side** — Postgres. Normalized, transactional, the source of
  truth. `OrderController` / `OrderService` write here.
- **Query (read) side** — MongoDB `order_views`. A denormalized document per
  order, exactly the shape the UI needs, **no joins**. `OrderViewController`
  reads here; `OrderProjectionConsumer` keeps it up to date from events.

### Why bother
- Reads and writes scale independently (catalog/history reads dwarf writes).
- Each store is tuned for its job: Postgres for consistency, Mongo for flexible
  read-optimized documents.
- The read shape can evolve (add fields, new projections) by replaying events,
  without touching the write schema.

### The trade-off: eventual consistency
There's a short delay between placing an order (Postgres committed) and it
appearing/confirming in the Mongo view (after the event is relayed and
projected). The UI (`OrdersPage`) reads the view and polls every 2s so you can
literally watch PENDING → CONFIRMED catch up. Accepting this delay is the price
of the decoupling — and for an order-history view it's completely fine.

### Two order endpoints now exist — on purpose
| Endpoint | Store | Consistency | Use |
|----------|-------|-------------|-----|
| `GET /api/orders?customerId=` | Postgres | strong | authoritative, immediate |
| `GET /api/order-views?customerId=` | Mongo | eventual | scalable read model |

## Try it

```bash
docker compose up -d postgres redis kafka mongodb
cd backend && mvn spring-boot:run
```

```bash
# Place an order
curl -s -XPOST localhost:8080/api/orders -H 'Content-Type: application/json' \
  -d '{"customerId":"demo-customer","items":[{"productId":1,"quantity":2}]}'

# Immediately: write side already shows it (PENDING or CONFIRMED)
curl -s 'localhost:8080/api/orders?customerId=demo-customer'

# A moment later: read model catches up and shows CONFIRMED
curl -s 'localhost:8080/api/order-views?customerId=demo-customer'

# Watch events on the topic
docker exec -it ecom-kafka kafka-console-consumer \
  --bootstrap-server localhost:9092 --topic orders.events --from-beginning

# Inspect the read model
docker exec -it ecom-mongo mongosh ecommerce_read --eval 'db.order_views.find().pretty()'

# Peek at the outbox (published flag flips to true after relay)
docker exec -it ecom-postgres psql -U ecommerce -c \
  'select id, event_type, published from outbox_events order by id;'
```

## File map for this phase

```
backend/src/main/java/com/learn/ecommerce/
  config/KafkaConfig.java                       topic + partition declaration
  messaging/KafkaTopics.java                    topic name constants
  messaging/event/OrderEvents.java              versioned event payloads
  messaging/ProcessedEventGuard.java            consumer-side idempotency (Redis)
  messaging/outbox/OutboxEvent.java             outbox JPA entity
  messaging/outbox/OutboxRepository.java        unpublished-events query
  messaging/outbox/OutboxAppender.java          append within business txn
  messaging/outbox/OutboxRelay.java             transactional batch publish
  messaging/outbox/OutboxPoller.java            @Scheduled + distributed lock
  order/OrderService.java                        emits OrderPlaced/Confirmed to outbox
  order/OrderProcessingConsumer.java             ORDER_PLACED → CONFIRMED
  order/projection/OrderView.java                Mongo read-model document
  order/projection/OrderViewRepository.java      Mongo repo
  order/projection/OrderProjectionConsumer.java  events → Mongo view
  order/projection/OrderViewController.java       read-side query API
backend/src/main/resources/db/migration/V3__outbox.sql
backend/src/test/java/com/learn/ecommerce/EventDrivenOrderFlowTest.java
frontend/src/pages/OrdersPage.jsx               reads eventually-consistent view
docker-compose.yml                              + kafka (KRaft) + mongodb
```

## Gaps still open (later phases)

- No auth, no rate limiting — anyone can place orders. → Phase 4.
- No visibility into consumer lag, outbox backlog, or event throughput. → Phase 5.
- Single instance in practice; the distributed lock is ready for scale-out. → Phase 6.
- Failed events have no dead-letter handling yet (a poison message would retry
  forever). A DLQ is a natural Phase 5/6 hardening step.
