# Phase 2 — Redis: Caching, Idempotency, and Distributed Locking

**Goal:** introduce Redis and use it for the three jobs it's best at in a
production backend — caching hot reads, deduplicating retried writes
(idempotency), and coordinating work across instances (distributed locks).

This phase closes three of the gaps called out at the end of
[phase-1-core.md](phase-1-core.md#known-gaps-closed-by-later-phases).

## What's added

- Redis service in `docker-compose.yml` (persistent, AOF enabled)
- Spring cache abstraction backed by Redis (`CacheConfig`)
- `@Cacheable`/eviction on the product read paths
- `IdempotencyService` + `Idempotency-Key` support on `POST /api/orders`
- `DistributedLock` utility (SET NX + Lua release)
- Frontend sends an `Idempotency-Key` per checkout
- Integration test against real Postgres + Redis

## Concept 1 — Caching

### The problem
The product catalog is read on nearly every page load but changes rarely. Every
read hitting Postgres wastes the database's most contended resource under load.

### The solution
Spring's cache abstraction. `@Cacheable` on `ProductService.findById` /
`findAll` stores results in Redis. The first call populates the cache; later
calls within the TTL skip the DB entirely.

```
GET /products/1  ──▶ findById(1)
                      │  cache miss → query Postgres → store in Redis (TTL 10m)
GET /products/1  ──▶ findById(1)
                      │  cache HIT  → return from Redis, DB untouched
```

### The hard part: invalidation
> "There are only two hard things in CS: cache invalidation and naming things."

A cache that serves stale data is worse than no cache. Two events make product
data stale, and we handle both:

| Event | Stale data | Where we evict |
|-------|-----------|----------------|
| New product created | catalog listing | `@CacheEvict(productList)` on `ProductService.create` |
| Order placed (stock drops) | product stock + listing | programmatic evict in `OrderService.placeOrder` |

We evict the order-affected products programmatically (not with declarative
`@CacheEvict`) because the set of keys is dynamic — it depends on the order's
line items.

### Design choices in `CacheConfig`
- **JSON values**, not Java serialization → readable via `redis-cli`, and not
  tied to Java class versions.
- **Per-cache TTLs**: single products live 10 min; the catalog listing lives
  only 2 min because it aggregates more and goes stale faster.
- **Don't cache nulls** → a missing product shouldn't pin a negative result.

### Try it
```bash
docker compose up -d postgres redis
# hit the endpoint twice; the second is served from Redis
curl localhost:8080/api/products/1
curl localhost:8080/api/products/1
# inspect what's cached
docker exec -it ecom-redis redis-cli KEYS '*'
docker exec -it ecom-redis redis-cli GET products::1
```

## Concept 2 — Idempotency

### The problem
`POST /orders` is not idempotent: call it twice, get two orders. But networks
drop responses all the time. A client that retries (or a user who double-clicks)
must not be charged twice. This is one of the most important patterns in payment
and ordering systems.

### The solution: `Idempotency-Key`
The client generates a UUID **once per logical operation** and sends it as the
`Idempotency-Key` header. It reuses the *same* key on retries. The server
(`IdempotencyService`) keys results on it in Redis:

```
            ┌─────────────── SET idem:<key> "IN_PROGRESS" NX PX 24h ──────────┐
            │                                                                 │
   reserved?├── YES (we won) ─▶ run placeOrder ─▶ store "DONE:<json>" ─▶ return│
            │                          │ on error: DELETE key, rethrow         │
            └── NO (key exists) ─▶ read value                                  │
                                   ├── "DONE:<json>" ─▶ return cached response  │
                                   └── "IN_PROGRESS"  ─▶ 409 duplicate in-flight │
```

Three outcomes:
1. **First request** — reserves the key, runs the order, caches the response.
2. **Retry after completion** — returns the *stored* response, no second order.
3. **Retry while still running** — `409 Conflict` (a true concurrent duplicate).

### Why `SET NX PX` is the right primitive
`SET key val NX PX ttl` is a single atomic command:
- `NX` — only set if absent → exactly one caller wins the race.
- `PX ttl` — auto-expire (24h) so keys don't accumulate forever and a crashed
  request eventually frees up.

No read-then-write race, no locks held, one round trip.

### Try it
```bash
KEY=$(uuidgen)
BODY='{"customerId":"demo","items":[{"productId":1,"quantity":1}]}'
# Same key twice → same order id, stock drops only once.
curl -s -XPOST localhost:8080/api/orders -H "Content-Type: application/json" \
     -H "Idempotency-Key: $KEY" -d "$BODY"
curl -s -XPOST localhost:8080/api/orders -H "Content-Type: application/json" \
     -H "Idempotency-Key: $KEY" -d "$BODY"
```

## Concept 3 — Distributed locking

### Pessimistic DB lock vs. distributed lock
Phase 1 used `SELECT … FOR UPDATE` for inventory and we **keep it** — it's the
right tool when the thing you're protecting is a database row, because the lock
and the data live in the same transaction.

A distributed lock (Redis) is for protecting things that *aren't* a single DB
row, across instances that may not even share a database:
- "only one instance runs this nightly reconciliation job"
- guarding a call to an external API with no transactional semantics
- a critical section spanning multiple datastores

### How `DistributedLock` works
```
acquire : SET <key> <random-token> NX PX <ttl>     (mutual exclusion + safety TTL)
work    : run the critical section
release : Lua script — DELETE only if value == our token   (atomic check-and-del)
```

The token + Lua release is the subtle, essential part: if our work outran the
TTL, the lock may have expired and been re-acquired by someone else. We must
**not** delete *their* lock. Comparing the token and deleting in one atomic Lua
script prevents that.

### Honest limitations
- Single-node Redis: on failover to a replica that missed the `SET`, two holders
  are possible. The **Redlock** algorithm (locking a majority of independent
  nodes) mitigates this; deliberately out of scope here.
- Always set TTL > worst-case critical section, and keep critical sections short.

`DistributedLock` is provided as a building block (with a unit-style usage:
`executeLocked(key, ttl, () -> …)`); Phase 3's async workers are the natural
first consumer.

## When to use which coordination tool (cheat sheet)

| Need | Tool | Phase |
|------|------|-------|
| Prevent lost updates, low contention | optimistic `@Version` | 1 |
| Prevent overselling one DB row | pessimistic `SELECT … FOR UPDATE` | 1 |
| Dedupe retried/duplicate writes | idempotency key in Redis | 2 |
| Coordinate non-DB work across instances | Redis distributed lock | 2 |

## New error responses

| Status | When |
|--------|------|
| 409 Conflict | duplicate request with an in-flight `Idempotency-Key` |
| 503 Service Unavailable | distributed lock could not be acquired |

## File map for this phase

```
backend/src/main/java/com/learn/ecommerce/
  config/CacheConfig.java                     Redis cache manager, TTLs, JSON values
  common/idempotency/IdempotencyService.java  Idempotency-Key dedup via SET NX
  common/lock/DistributedLock.java            SET NX + Lua release lock
  product/ProductService.java                 @Cacheable / @CacheEvict
  order/OrderService.java                     programmatic cache eviction on order
  order/OrderController.java                   reads Idempotency-Key header
  common/exception/GlobalExceptionHandler.java 409 + 503 mappings
backend/src/test/java/com/learn/ecommerce/
  RedisIdempotencyAndCacheTest.java           real Postgres + Redis test
frontend/src/api/client.js                    sends Idempotency-Key on checkout
docker-compose.yml                            + redis service
```

## Gaps still open (later phases)

- Everything is still synchronous — no events, no async processing. → Phase 3.
- No auth, no rate limiting. → Phase 4.
- No metrics on cache hit ratio or lock contention yet. → Phase 5.
