# Learn-Commerce — Interview Preparation Brief

A deep, interview-ready walkthrough of the stack, the *why* behind each choice,
the edge cases that bite in production, and a rapid-fire Q&A bank. Aimed at a
senior (≈10 YOE) bar: interviewers there reward a coherent architectural
narrative, honesty about trade-offs, and depth on failure modes — not feature
name-dropping.

> **How to use this doc.** The "Talking points" are what you say out loud. The
> "If they push" lines are the depth they'll dig for. The "Edge cases" are what
> separates someone who *built* it from someone who *read about* it. Read the
> [thesis](#the-thesis-memorize-this) first; almost everything ladders up to it.

---

## Table of contents

1. [The thesis](#the-thesis-memorize-this)
2. [Fundamentals refresher](#0-fundamentals-refresher-dont-skip)
3. [Backend core](#1-backend-core--spring-boot-3-java-17)
4. [Persistence & locking](#2-persistence--postgresql-jpahibernate-flyway)
5. [Redis: cache, idempotency, locks](#3-redis--three-jobs-one-store)
6. [Kafka, Outbox, CQRS](#4-kafka--transactional-outbox--cqrs)
7. [MongoDB read model](#5-mongodb--the-cqrs-read-model)
8. [Security & rate limiting](#6-security--stateless-jwt-authz-rate-limiting)
9. [Observability](#7-observability--the-three-pillars)
10. [Docker & Kubernetes](#8-containers--kubernetes-scaling)
11. [Cross-cutting themes](#9-cross-cutting-themes-interviewers-score)
12. [Rapid-fire Q&A bank](#10-rapid-fire-qa-bank)
13. [What I'd do differently in real prod](#11-what-id-do-differently-in-real-prod-maturity-signal)
14. [Whiteboard diagram](#12-whiteboard-diagram)

---

## The thesis (memorize this)

> "It's an e-commerce/orders system built as a production-shaped reference:
> Spring Boot 3 / Java 17 backend, React frontend, PostgreSQL as the source of
> truth, Redis for caching/idempotency/locking, Kafka for event-driven
> processing via a transactional outbox, MongoDB as a CQRS read model, stateless
> JWT auth with distributed rate limiting, the three observability pillars, and
> Kubernetes with an HPA. The organizing principle is: **push every piece of
> shared state out of the application process, so the backend is stateless and
> can scale horizontally.**"

That last sentence is the spine. When an interviewer asks "where does X live?"
the answer is almost always "outside the app, in Redis/Postgres/Kafka — on
purpose, so any replica can serve any request."

---

## 0. Fundamentals refresher (don't skip)

Seniors get caught out on basics because they over-prepare the exotic parts.
Have crisp one-liners for these:

- **ACID** — Atomicity (all-or-nothing), Consistency (constraints hold),
  Isolation (concurrent txns don't corrupt each other), Durability (committed =
  survives a crash). Postgres gives you all four.
- **CAP** — under a network *partition* you choose Consistency or Availability.
  It's not "pick 2 of 3 always"; the C-vs-A choice only forces itself *during* a
  partition. Our write path favors consistency; the read model favors
  availability (serves possibly-stale data).
- **Idempotency** — same operation applied N times has the same effect as once.
  GET/PUT/DELETE are idempotent by HTTP semantics; **POST is not**, which is why
  we add idempotency keys.
- **At-least-once vs at-most-once vs exactly-once** — at-least-once may
  duplicate (retry on uncertainty), at-most-once may lose (never retry),
  exactly-once is mostly a myth across system boundaries — you *approximate* it
  with at-least-once delivery + idempotent processing.
- **Optimistic vs pessimistic locking** — pessimistic locks up front (good for
  high contention, costs throughput); optimistic detects conflict at commit via
  a version and retries (good for low contention).
- **Stateless vs stateful service** — stateless keeps no per-client state in the
  process between requests; that's what lets you load-balance across replicas
  and scale horizontally.
- **HTTP status codes you'll be asked about** — 200/201, 400 (bad input), 401
  (not authenticated), 403 (authenticated but not allowed), 404, 409 (conflict),
  422 (semantically invalid, e.g. insufficient stock), 429 (rate limited), 503
  (temporarily unavailable). We use all of these deliberately.
- **N+1 query problem** — lazy-loading a collection inside a loop fires one
  query per row. Fix with fetch joins / `@EntityGraph` / batch size. We disable
  open-session-in-view so this can't hide outside a transaction.

---

## 1. Backend core — Spring Boot 3, Java 17

**What/why.** Spring Boot 3.3.5 on Java 17, Maven. Layered architecture:
Controller → Service → Repository → Entity. Chosen for convention-over-config,
a mature ecosystem, and first-class integration with everything else here.

**How it's wired.**
- Controllers are thin: `@Valid` on request DTOs, identity from
  `Authentication`, delegate to services.
- Services own transaction boundaries (`@Transactional`) and business logic.
- DTOs are immutable Java `records`.
- One `@RestControllerAdvice` (`GlobalExceptionHandler`) maps domain exceptions
  → HTTP statuses, so controllers throw and never hand-build error bodies.

**Talking points.**
- Layered architecture → testability and a single, obvious transaction boundary.
  - *In plain terms:* code splits Controller → Service → Repository, and **only**
    the service layer is `@Transactional`, so there's exactly one place a DB
    transaction begins and ends — no hunting for it. Each layer depends on the one
    below through an interface, so the service is testable without a web server or
    real DB.
- `open-in-view: false` is set deliberately: it disables Open-Session-In-View so
  lazy loads can't silently fire in the view layer (a classic prod N+1 footgun).
  - *In plain terms:* by default Spring keeps the Hibernate session open until the
    JSON is rendered, so a lazy relationship (e.g. `order.getItems()`) can hit the
    DB *during serialization*, outside any transaction — and inside a loop that's
    the N+1 explosion. Off = all loading happens inside the service transaction,
    so a missing fetch fails loudly in dev instead of silently in prod.
- DTOs decouple the API contract from the persistence model — no Hibernate
  proxies or lazy collections leaking into JSON.
  - *In plain terms:* controllers return record DTOs, never entities. Serializing
    an entity could trip a lazy proxy (extra queries / `LazyInitializationException`)
    and would chain your JSON contract to your table schema — a column rename would
    break clients.

**Edge cases / gotchas.**
- **Bean validation only fires with `@Valid`.** Forgetting it on a nested object
  (e.g. the list of order lines) silently skips validation — we annotate the
  list element type and the field.
  - *In plain terms:* `@NotNull`/`@Min` are inert unless the parameter is `@Valid`.
    The trap: `@Valid` on a *list* field validates the list but **not the elements**
    unless the element type is annotated too (`List<@Valid OrderLine>`). Miss that
    and bad line items pass straight through.
- **Exception mapping order** — a too-broad handler can swallow specific ones;
  the advice maps the narrow exceptions explicitly.
  - *In plain terms:* a broad `Exception.class` handler can intercept an error
    before the specific `InsufficientStockException` handler runs, collapsing
    everything to a generic 500. Map the narrow exceptions explicitly so each gets
    its right status (409/422/etc.).

**If they push.**
- *"Where do transactions begin/end?"* At the service method. `placeOrder` is one
  `@Transactional` unit: decrement inventory + save order + write outbox row,
  atomic together.
- *"Constructor vs field injection?"* Constructor (via Lombok
  `@RequiredArgsConstructor`) — makes dependencies explicit, final, and the bean
  testable without a Spring context.

---

## 2. Persistence — PostgreSQL, JPA/Hibernate, Flyway

**What/why.** Postgres is the normalized source of truth (products, inventory,
orders, order_items, users) with FKs and ACID transactions. JPA/Hibernate ORM.
Flyway for versioned migrations.

**How it's wired.**
- `ddl-auto: validate` — Hibernate **never** alters schema. Flyway owns DDL via
  ordered, immutable migrations (`V1…V4`). On boot Hibernate only validates that
  mappings match the migrated schema. This is how you get reproducible schema
  across dev/CI/prod.

**Locking (a favorite topic).**
- **Pessimistic** for inventory: `SELECT ... FOR UPDATE` during order placement.
  Concurrent orders for the same product serialize on the row lock → **can't
  oversell**. Correct for a hot, contended row.
- **Optimistic** (`@Version`) for low-contention entities: let the write proceed,
  detect conflict at commit, retry.

**Edge cases / gotchas.**
- **Deadlocks under multi-line orders.** If order A locks product 1 then 2, and
  order B locks 2 then 1, they can deadlock. Mitigation: **acquire locks in a
  consistent order** (e.g. sort line items by productId before locking). Worth
  raising proactively — it shows you've thought past the happy path.
- **Lock held for the whole transaction.** FOR UPDATE holds until commit, so a
  long transaction throttles throughput on that row. Keep the txn tight.
- **`validate` fails the app on drift** — intentional: a schema mismatch should
  stop startup, not silently mis-map.
- **Flyway migrations are immutable** — never edit a shipped `V` file; add a new
  one. Editing breaks the checksum and Flyway refuses to start.

**If they push.**
- *"Isolation level?"* Postgres default READ COMMITTED; FOR UPDATE gives the
  row-level serialization we need without going SERIALIZABLE globally.
- *"FOR UPDATE vs atomic `UPDATE ... SET qty = qty - ? WHERE qty >= ?`?"* The
  atomic conditional UPDATE is a valid, often-better alternative (no read-then-
  write window). We use the explicit lock because the service reads → validates →
  writes and wants the row stable across that sequence; I'd call the atomic form
  out as the higher-throughput option.
- *"Connection pool?"* HikariCP (Spring Boot default). Pool size is a capacity
  knob that interacts with replica count — N replicas × pool size must not exceed
  Postgres `max_connections`.

---

## 3. Redis — three jobs, one store

Keep these **separate**; interviewers test whether you conflate them.

**(a) Caching** — Spring Cache (`@Cacheable`/`@CacheEvict`) over Redis. Product
reads cached; on stock change the service **programmatically evicts** affected
per-product entries and clears the catalog list (declarative eviction can't
target a dynamic key set). Per-cache TTLs.

**(b) Idempotency** — write ops accept an `Idempotency-Key` header, stored with
`SET key val NX PX <ttl>` (set-if-absent + expiry). A retry with the same key
returns the original result instead of duplicating the order. This is how
Stripe's API behaves.

**(c) Distributed lock** — `SET NX` to acquire; **Lua script for atomic release**
that checks the caller's token before deleting. Guards the outbox poller so only
one instance publishes.

**Edge cases / gotchas.**
- **Lock expiry vs work duration.** If the TTL expires while you're still working,
  another process acquires the lock and you now have two workers. The token check
  on release prevents *deleting the wrong lock*, but not the overlap itself —
  mitigations: size the TTL above worst-case work time, or use a watchdog that
  renews. Be honest that the simple version doesn't fence against this; fencing
  tokens (monotonic counters checked by the resource) are the rigorous fix.
- **Idempotency key + concurrent retries.** Two identical requests racing: the
  `NX` ensures only one wins the insert; the loser must wait for / read the
  stored result rather than proceeding. Edge: what if the first request is still
  *in flight* (no result yet)? You need an "in-progress" marker or the second
  caller can get a partial/empty result — a real subtlety worth naming.
- **Cache stampede / thundering herd.** When a hot key expires, many requests
  miss simultaneously and hammer the DB. Mitigations: short randomized TTL jitter,
  request coalescing, or cache-aside with a lock. Not implemented here; good to
  mention as a known gap.
- **Cache/DB consistency.** We evict on write (not write-through), so there's a
  tiny window where a concurrent read could repopulate stale data between the DB
  commit and the evict. Acceptable for product stock display; name it.
- **Redis is a single point of failure here.** One node. Production wants Redis
  Sentinel/Cluster for HA.

**If they push.**
- *"Why Lua for release?"* Release must be atomic: "if value == my token, delete."
  As GET-then-DEL it's a race; Lua runs server-side atomically.
- *"Is this Redlock?"* No — single-instance lock with correct token-checked
  release, honest about its guarantees. Redlock (multi-master) is contested
  (Kleppmann's critique re: clock assumptions); single-node + fencing is the
  teachable, defensible unit.
- *"Why safe across replicas?"* That's the point — externalizing cache/lock/
  idempotency state to Redis is what lets N pods share one namespace.

---

## 4. Kafka — Transactional Outbox + CQRS

The section that separates senior from mid. Spend the most prep here.

**The problem: dual-write.** "Save order to Postgres AND publish to Kafka" is two
systems with no shared transaction. DB commits, Kafka publish fails (or vice
versa) → lost or phantom event. You **cannot** make those two atomic directly.

**The solution: Transactional Outbox.**
1. In the **same DB transaction** as the order save, insert an `outbox` row. Two
   writes, one database, one atomic commit — dual-write eliminated.
2. A separate **OutboxPoller** (`@Scheduled`) reads unsent rows, relays to Kafka,
   marks them sent.
3. Poller guarded by the **Redis lock** so in multi-instance deployments only one
   publishes — no double-publish.

**Delivery: at-least-once + idempotent consumers = effectively-once *processing*.**
- Producer: `acks=all` + `enable.idempotence=true`.
- Consumer: **manual offset ack** — commit offset only *after* successful
  processing; a crash mid-processing reprocesses rather than loses.
- Duplicates are therefore possible → every consumer is **idempotent** via a
  `ProcessedEventGuard` (dedupe on event id).

**Ordering.** Partition key = `orderId` → all events for one order land on one
partition, processed in order; different orders parallelize across partitions.

**Fan-out (CQRS).** Two consumer groups on the same topic, independently:
- `order-processing` → PENDING → CONFIRMED, emits OrderConfirmed (via outbox).
- `order-projection` → upserts the denormalized `OrderView` into MongoDB.

**Spring gotcha.** The outbox relay is a **separate bean** to avoid the
self-invocation `@Transactional` proxy pitfall — calling a `@Transactional`
method from within the same class bypasses the proxy and the annotation no-ops.

**Edge cases / gotchas.**
- **Poller publishes, then crashes before marking sent** → row re-published →
  duplicate → consumer idempotency absorbs it. The system is *designed* around
  this, not surprised by it.
- **Outbox table growth.** Sent rows accumulate; you need a reaper/retention job
  or the table bloats. Name it as an operational concern.
- **Poison message.** A consistently-failing event blocks manual-ack progress on
  its partition. Production needs a retry policy + dead-letter topic; otherwise
  one bad message stalls the partition.
- **Consumer rebalance + manual ack.** During a rebalance an un-acked message may
  be redelivered to another consumer — fine *because* consumers are idempotent.
- **Ordering only holds per partition.** Cross-order ordering is not guaranteed
  and shouldn't be relied on.
- **Increasing partitions later breaks key→partition stability** (the hash maps
  differently), so in-flight ordering guarantees can be disrupted by repartition.

**If they push.**
- *"Why not Kafka exactly-once / transactions?"* Kafka EOS only spans Kafka→Kafka;
  it doesn't cover your Postgres write. The outbox is what bridges DB and broker.
  This is the killer answer.
- *"Consistency model?"* Read model is **eventually consistent** — brief window
  after placement before the Mongo projection catches up. Explicit, acceptable
  for order history; hence separate write (`/api/orders`, strong, from Postgres)
  and read (`/api/order-views`, eventual, from Mongo) endpoints.
- *"KRaft?"* Kafka in KRaft mode — no ZooKeeper; the broker also runs the
  controller quorum. Single broker here (RF=1), not HA — a known learning cut.

---

## 5. MongoDB — the CQRS read model

**What/why.** CQRS = Command Query Responsibility Segregation. Write model
(Postgres, normalized for correctness) is poor for "customer's order history" —
a multi-table join each time. Read model denormalizes each order into a single
self-contained `OrderView` document shaped for the UI, indexed by `customerId` —
no joins.

**Talking points.**
- The read store is **rebuildable** — a projection of events, not a source of
  truth. Drop it and replay.
- Each store tuned for its job: Postgres for integrity, Mongo for fast
  denormalized reads that scale independently of writes.

**Edge cases / gotchas.**
- **Out-of-order / duplicate projection events.** The projector upserts and is
  keyed by orderId, and confirmation only advances state — so a replayed
  ORDER_PLACED after ORDER_CONFIRMED must not regress status. Guard the
  transition (don't blindly overwrite a CONFIRMED view back to PENDING).
- **Read-your-own-write.** A user who just placed an order may not see it in the
  read model for a moment. UI mitigates by polling; a stricter UX would read the
  write side for the actor's own just-created entity.
- **Projection lag monitoring.** In prod you'd alert on consumer lag; unbounded
  lag = stale reads.

**If they push.**
- *"Why not a Postgres read replica?"* A replica scales reads but keeps the
  **normalized schema** — you still join. CQRS lets the read shape diverge
  entirely from the write shape.

---

## 6. Security — stateless JWT, authz, rate limiting

**Auth: stateless JWT (HS256, jjwt).** Login/register issues a signed token with
`sub`, `role`, issuer, expiry. `JwtAuthenticationFilter` (a
`OncePerRequestFilter`) verifies it per request and populates the
`SecurityContext`. No server-side session.

- **Why stateless matters:** any replica validates any token with no shared
  session store — prerequisite for horizontal scaling. State pushed out again.
- **Trade-off (volunteer it):** JWTs can't be cheaply revoked before expiry → short
  TTL (60 min); prod adds refresh tokens / a denylist.
- **"Signed, not encrypted":** payload is base64, readable by anyone; never put
  secrets in it. Signature = integrity, not confidentiality.

**Passwords: BCrypt** — salted, adaptive, deliberately slow. Never fast hashes
(MD5/SHA) for passwords.

**Authorization — defense in depth.**
- URL rules: public `/api/auth/**` and `GET /api/products/**`; `POST
  /api/products/**` → `ROLE_ADMIN`; everything else authenticated.
- Method-level `@PreAuthorize("hasRole('ADMIN')")` via `@EnableMethodSecurity`.
- **Ownership:** identity from the JWT subject, **never the request body** —
  `CreateOrderRequest` has no `customerId` field; the controller reads
  `Authentication.getName()`. Asking for another user's order returns **404, not
  403**, so the API doesn't leak that the resource exists.

**Rate limiting: Bucket4j token-bucket over Redis.** Bucket refills at a steady
rate up to capacity; each request consumes a token; empty → **429**. Keyed by
user when authenticated, by IP (X-Forwarded-For aware) when anonymous;
authenticated callers get a larger bucket. Redis-backed so the limit is **shared
across replicas**. **Filter order is deliberate:** JWT filter runs *before* the
rate-limit filter so we already know the caller and can pick their bucket.

**Edge cases / gotchas.**
- **Clock skew** between issuer and verifier can wrongly reject/accept tokens
  near expiry — allow a small leeway.
- **`X-Forwarded-For` spoofing.** Anonymous limiting by IP trusts the proxy
  header; behind an untrusted hop a client can spoof IPs to dodge limits. Only
  trust XFF from known proxies.
- **Algorithm-confusion attacks** (`alg: none`, RS↔HS confusion) — the library
  pins the expected algorithm; never trust the token's self-declared `alg`.
- **Logout with stateless JWT** is "client drops the token" — the token remains
  valid until expiry. True revocation needs server state (denylist), which
  trades away pure statelessness.
- **Rate-limit fairness behind NAT** — many users sharing one public IP share an
  anonymous bucket. Authenticated keying avoids this once logged in.

**If they push.**
- *"401 vs 403?"* Configured an `HttpStatusEntryPoint(401)` because Spring's
  default on a token API is 403; 401 = "not authenticated", 403 = "authenticated
  but not allowed."
- *"CSRF?"* Disabled — CSRF defenses are for cookie/session auth; a stateless
  bearer-token API isn't exposed the same way (the token isn't auto-sent by the
  browser like a cookie).
- *"Why HS256 not RS256?"* HS256 (shared secret) is simplest for a single
  service. RS256 (asymmetric) is better when many services must *verify* tokens
  without holding the *signing* key — I'd switch for a multi-service estate.

---

## 7. Observability — the three pillars

Frame it as "is the system healthy, and if not, **why**?" Name the pillars.

**Metrics — Micrometer → Prometheus → Grafana.** Micrometer = vendor-neutral
metrics facade (SLF4J-for-metrics). `/actuator/prometheus` exposes them.
**Prometheus is pull-based** — it scrapes on a schedule; the app doesn't push.
Histogram buckets enabled for HTTP so Grafana computes real **p95/p99** (not a
misleading average). **Custom business metrics:** `orders.placed`,
`orders.rejected{reason=insufficient_stock}`, created at startup so panels read 0
not "No data". `@Observed`/`@Timed` on `placeOrder` yields **both** a Prometheus
timer and a Zipkin span from one annotation.

**Logs — structured JSON → Filebeat → Elasticsearch → Kibana.** Logback emits one
JSON object per line with `level`, `logger`, `service`, `traceId`, `spanId` as
first-class fields. Filebeat ships to ES; Kibana queries. *Why structured:* you
can't grep across many replicas; JSON enables filter/aggregate.

**Traces — Micrometer Tracing + Brave → Zipkin.** Auto-instruments HTTP, JDBC,
Kafka, and **propagates trace context across the Kafka boundary** — the HTTP
request that placed the order and the async consumer that confirmed it share one
trace.

**The payoff — cross-pillar correlation.** Trace id is woven into the log
pattern. Debugging flow: Grafana shows a p99 spike → Kibana filter by time/level,
copy the failing request's `traceId` → paste into Zipkin to see which span ate
the time. *Tell that story.*

**Edge cases / gotchas.**
- **Metric cardinality explosion** — never tag with unbounded values
  (`customerId`, `orderId`, raw URLs with ids). Each label combination is a new
  time series; this is the #1 way to OOM Prometheus. We use the bounded `reason`
  tag.
- **Sampling vs completeness in tracing** — 100% in dev, ~10% in prod. Sampled-out
  requests have no trace, so don't expect every logged error to have one.
- **Log volume & PII** — structured logs are cheap to over-produce; watch volume
  and never log tokens/passwords/PII.
- **Counter resets on restart** — always graph `rate(counter[window])`, not the
  raw counter, so restarts don't look like cliffs.

---

## 8. Containers & Kubernetes scaling

**Docker — multi-stage, non-root.** Backend: Maven builder → slim JRE runtime
(no build tooling in the final image = smaller surface, faster pulls); cached
dependency layer; non-root user; `-XX:MaxRAMPercentage` so the JVM respects the
pod's cgroup memory limit, not the node's RAM. Frontend: Node build → nginx
serving static files + reverse-proxying `/api` to the backend Service (single
origin, no CORS); SPA fallback for client routing.

**Kubernetes.** ConfigMap (config) vs Secret (credentials) — 12-factor split
(honest caveat: a Secret is base64, not encryption). Stateless backend Deployment
behind a ClusterIP Service; in-cluster DNS (`postgres`, `redis`, `kafka`) matches
config. **Three probes** (articulate clearly — common trap):
- **Liveness** → wedged? Fail → restart.
- **Readiness** → ready for traffic? Fail → pull out of Service endpoints, **no
  restart** (warming-up pod gets no traffic).
- **Startup** → guards slow JVM boot so liveness/readiness don't kill a cold
  start.
- The trap: confusing the two → restart loops or black-holed traffic.

**HPA — the headline.** Scales backend 2→10 replicas at 60% CPU. **Utilization =
usage / request**, which is *why* the Deployment sets a CPU `request` — no
request, no denominator, no HPA. `behavior` tuned: scale **up fast** (absorb
spikes), **down slow** (avoid flapping). Works **only because the backend is
stateless** — and now you tie the whole interview together: sessions → stateless
JWT, buckets/idempotency/locks/cache → Redis, ordering/dedup → Kafka.

**Edge cases / gotchas.**
- **CPU-based HPA misses I/O-bound saturation.** If pods are blocked on DB/locks,
  CPU stays low while latency climbs and the HPA won't react. Better signal:
  custom/latency metrics via the custom-metrics API (named as a next step).
- **Scale-down flapping** — handled by the long scale-down stabilization window.
- **Cold-start lag** — new JVM pods take ~30–45s to be ready; HPA reaction isn't
  instant, so brief overload during a spike is expected. Min replicas = 2 cushions
  it.
- **DB connection ceiling** — scaling pods multiplies connection-pool demand;
  10 pods × pool size can exhaust Postgres `max_connections`. Real scaling needs
  a pooler (PgBouncer).
- **Ephemeral infra** — Postgres/Mongo run as Deployments with `emptyDir` →
  **data wiped on pod restart**. Fine for learning; prod uses StatefulSets+PVCs or
  managed DBs. Always name this.
- **PodDisruptionBudget** keeps ≥1 backend pod during *voluntary* disruptions
  (node drain); it doesn't protect against a node crash — that's what >1 replica
  is for.

---

## 9. Cross-cutting themes interviewers score

1. **Statelessness as the organizing principle.** The headline; everything else
   serves it.
2. **Consistency models.** Strong (Postgres write path) vs eventual (Mongo read
   model, async confirmation). Know *where* each lives and *why* the trade is OK.
3. **Failure handling / delivery semantics.** Dual-write → outbox; at-least-once →
   idempotent consumers; retries → idempotency keys. Designed *for* duplicates and
   crashes, not against them.
4. **Defense in depth.** Authz at URL, method, and service-ownership layers;
   404-not-403 to avoid info leakage.
5. **Testing philosophy.** Testcontainers — real Postgres/Redis/Kafka/Mongo in
   integration tests, **no mocks for infrastructure**, because mocked tests pass
   while real migrations/locking break. (Build note: tests are skipped *inside*
   the Docker image build because Testcontainers needs a Docker daemon; they run
   in CI.)
6. **Knowingly-chosen trade-offs.** Single Kafka broker (RF=1), ephemeral infra
   Deployments, base64 Secrets, single Redis. Naming your own cut corners is a
   strong senior signal.

---

## 10. Rapid-fire Q&A bank

Tight answers; expand only if asked.

**Architecture**
1. *Why microservice-y patterns in a monolith?* It's a modular monolith
   demonstrating the patterns; one deployable, clean module seams. Easier to learn
   than premature service-splitting.
2. *Biggest single design decision?* Statelessness — externalizing all shared
   state so the backend scales horizontally.
3. *Where's the source of truth?* Postgres. Mongo is a derived, rebuildable
   projection.

**Data & consistency**
4. *Strong vs eventual consistency — where?* Strong on the order write path
   (Postgres txn); eventual on the read model and async confirmation.
5. *Prevent overselling?* Pessimistic row lock (`SELECT FOR UPDATE`) on inventory
   inside the order transaction.
6. *Optimistic vs pessimistic — when?* Optimistic for low contention (retry on
   version clash); pessimistic for hot contended rows.
7. *Deadlock risk?* Multi-line orders locking rows in different orders — fix by
   locking in a consistent (sorted) order.

**Messaging**
8. *Dual-write problem?* Can't atomically write DB + Kafka; solved with the
   transactional outbox.
9. *Exactly-once?* Approximated: at-least-once delivery + idempotent consumers.
10. *Duplicate event handling?* `ProcessedEventGuard` dedupes on event id.
11. *Ordering?* Per-partition via `orderId` key; not global.
12. *Poison message?* Needs retry + DLQ; current gap, would add for prod.

**Redis**
13. *Three Redis uses?* Cache, idempotency keys, distributed lock.
14. *Idempotency mechanism?* `SET NX PX` on the Idempotency-Key; retries return
    the stored result.
15. *Atomic lock release?* Lua: delete only if value == my token.
16. *Lock TTL expiring mid-work?* Overlap risk; mitigate with TTL sizing/watchdog;
    fencing tokens are the rigorous fix.

**Security**
17. *Why JWT?* Stateless — any replica verifies without a session store.
18. *JWT downside?* Hard to revoke pre-expiry → short TTL + (prod) refresh/
    denylist.
19. *Password storage?* BCrypt (salted, adaptive).
20. *401 vs 403?* 401 unauthenticated; 403 authenticated-but-forbidden.
21. *Stop ordering as another user?* Identity from JWT subject, never the body.
22. *Rate limit algorithm?* Token bucket (Bucket4j), Redis-backed, distributed.

**Observability**
23. *Three pillars?* Metrics, logs, traces.
24. *Prometheus pull or push?* Pull (scrape).
25. *Correlate a slow request across pillars?* Shared traceId in logs + spans.
26. *Cardinality risk?* Never tag metrics with unbounded values.

**Kubernetes**
27. *Liveness vs readiness?* Liveness restarts a wedged pod; readiness pulls a
    not-ready pod from traffic without restarting.
28. *How does the HPA decide?* CPU utilization = usage / request vs a target;
    needs resource requests set.
29. *Why can the backend scale?* It's stateless; shared state is in Redis/
    Postgres/Kafka.
30. *Config vs Secret?* ConfigMap for plain config, Secret for credentials
    (base64, not encrypted).

---

## 11. What I'd do differently in real prod (maturity signal)

Volunteering these shows you know the difference between a learning project and
production:

- **HA infrastructure** — Kafka RF≥3 with multiple brokers; Postgres with
  replicas/failover or a managed service; Redis Sentinel/Cluster; ES multi-node.
- **Stateful storage** — StatefulSets + PVCs (or managed DBs) instead of
  ephemeral `emptyDir`.
- **Secrets** — sealed-secrets / external secret manager / KMS, not base64.
- **Connection pooling at scale** — PgBouncer in front of Postgres so replica
  count doesn't exhaust connections.
- **Resilience** — retry + dead-letter topics for poison messages; circuit
  breakers (Resilience4j) on cross-component calls; outbox retention/reaper.
- **Autoscaling signal** — scale on latency / queue depth via custom metrics, not
  just CPU (I/O-bound work hides from CPU).
- **Token revocation** — refresh tokens + short-lived access tokens + a denylist
  for true logout/ban.
- **Cache stampede protection** — TTL jitter + request coalescing on hot keys.
- **Supply chain / security** — image scanning, NetworkPolicies, TLS at the
  Ingress, resource quotas, least-privilege RBAC.
- **Schema change safety** — expand/contract migrations (add column → backfill →
  switch reads → drop) so deploys stay zero-downtime.

---

## 12. Whiteboard diagram

Sketch this top-to-bottom; it encodes the whole system and the write/read split.

```
                       ┌─────────────┐
        Browser ─────▶ │   Ingress   │  (path routing)
                       └──────┬──────┘
                  /           │            /api
            ┌─────▼─────┐     │     ┌──────▼───────────────────────┐
            │ Frontend  │     │     │   Backend (stateless, 2–10)  │◀── HPA (CPU)
            │ nginx/SPA │─────┘     │   Spring Boot, JWT filter,   │
            └───────────┘           │   rate-limit filter          │
                                    └──┬───────┬───────┬───────┬───┘
                         WRITE (strong)│       │cache/ │       │ append (same txn)
                                       ▼       │lock/  ▼       ▼
                                 ┌──────────┐  │idem ┌─────┐ ┌──────────┐
                                 │ Postgres │◀─┴────▶│Redis│ │  OUTBOX  │ (in Postgres)
                                 │ (truth)  │        └─────┘ └────┬─────┘
                                 └────┬─────┘                     │ poller (lock-guarded)
                            READ (eventual)                       ▼
                                 ▲                            ┌───────┐
                                 │                            │ Kafka │ key=orderId
                          ┌──────┴──────┐                     └───┬───┘
                          │  MongoDB    │◀── projection  ┌────────┴────────┐
                          │ (read model)│    consumer    │ processing       │
                          └─────────────┘                │ consumer (→CONF) │
                                                         └──────────────────┘

Observability (cuts across all): Micrometer→Prometheus→Grafana (metrics),
Logback JSON→Filebeat→Elasticsearch→Kibana (logs), Micrometer Tracing→Zipkin
(traces). Trace id ties all three together.
```

---

### The "hard problem" story (one-shot demonstration of the whole stack)

> "The hard one was getting a state change to reliably reach both the database
> and Kafka — you can't wrap a transaction around two systems. I used a
> transactional outbox: the event is written to an outbox table in the same DB
> transaction as the business write, then a scheduled poller — guarded by a Redis
> distributed lock so only one instance publishes — relays it to Kafka. Delivery
> is at-least-once, so every consumer is idempotent via a processed-event guard.
> Net effect is effectively-once *processing* across a DB and a broker that share
> no transaction."

That single answer touches Postgres transactions, the dual-write problem, Kafka
delivery semantics, Redis locking, idempotency, and multi-instance safety.
