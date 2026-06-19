# Phase 1 — Core Vertical Slice

**Goal:** a working browser → API → database flow that exercises the
fundamentals every production backend is built on, before we add any distributed
infrastructure.

## What's in this phase

- Spring Boot REST API (products, inventory, orders)
- PostgreSQL persistence via Spring Data JPA
- Database transactions with correct boundaries
- Two complementary locking strategies
- Flyway schema migrations + seed data
- React catalog + order UI
- Integration tests against a real Postgres (Testcontainers)

## Concepts, explained

### 1. Layered architecture
`Controller → Service → Repository → Entity`. See
[00-architecture.md](00-architecture.md#layered-architecture). The rule of thumb:
HTTP stuff stays in controllers, business rules + transactions live in services,
data access lives in repositories.

### 2. Transactions (`@Transactional`)
Placing an order touches several rows: it decrements inventory for each line and
inserts the order plus its items. These must be **atomic** — if the 3rd line is
out of stock, the decrements for lines 1 and 2 must be undone.

`OrderService.placeOrder` is annotated `@Transactional`, so Spring wraps the
whole method in a single DB transaction. Any exception (including
`InsufficientStockException`) triggers a rollback, leaving the database exactly
as it was. This is the difference between a correct system and one that slowly
corrupts its own inventory counts.

`readOnly = true` on pure reads tells Hibernate to skip dirty-checking/flush — a
small, free performance win and a signal of intent.

### 3. Locking — why two kinds?

**Optimistic (`@Version`)** — every entity has a `version` column. On update,
Hibernate does `UPDATE … WHERE id = ? AND version = ?` and bumps the version. If
two transactions read version 3 and both try to write, the second one updates 0
rows and Hibernate throws. Cheap, no DB locks held — ideal when conflicts are
*rare* (e.g. editing a product).

**Pessimistic (`SELECT … FOR UPDATE`)** — `InventoryRepository.findByIdForUpdate`
acquires a row lock so a concurrent transaction *blocks* until we commit. We use
it for inventory decrements because under a flash sale, many orders hit the same
row at once and optimistic retries would thrash. Here we'd rather serialize and
guarantee we never oversell.

> Mental model: optimistic = "assume no conflict, detect if wrong";
> pessimistic = "assume conflict, prevent it up front." Pick based on contention.

**Try it:** open two terminals and fire concurrent orders for the last unit of a
product. Exactly one succeeds; the other gets a 422. The `FOR UPDATE` lock is
what makes that deterministic.

### 4. Flyway migrations
On startup Flyway runs the ordered SQL in `db/migration/` and records what it
applied in a `flyway_schema_history` table. Every environment (your laptop, CI,
prod) converges to the identical schema by replaying the same scripts. This is
how schema changes ship safely. We deliberately set Hibernate to `validate` so
it can never silently alter the schema behind Flyway's back.

- `V1__init_schema.sql` — tables + indexes
- `V2__seed_data.sql` — four demo products with stock

### 5. DTOs + validation
Requests/responses are Java `record`s (`ProductDtos`, `OrderDtos`), not entities.
`@Valid` + bean-validation annotations (`@NotBlank`, `@Min`) reject bad input at
the controller boundary with a 400 before any business logic runs. The
`GlobalExceptionHandler` turns domain exceptions into consistent JSON errors with
proper status codes (404 / 409 / 422 / 400).

### 6. Testing against a real database
`OrderFlowIntegrationTest` boots the app against a throwaway Postgres container.
It asserts the happy path (stock decrements, total is computed) *and* the
rollback path (insufficient stock leaves stock untouched). This catches bugs that
H2/mocks would mask — e.g. a Postgres-specific migration error or real lock
behaviour.

## API reference (Phase 1)

| Method | Path | Body | Returns |
|--------|------|------|---------|
| GET  | `/api/products`            | —                        | product list w/ stock |
| GET  | `/api/products/{id}`       | —                        | one product |
| POST | `/api/products`            | `CreateProductRequest`   | 201 created product |
| POST | `/api/orders`              | `CreateOrderRequest`     | 201 created order |
| GET  | `/api/orders/{id}`         | —                        | one order |
| GET  | `/api/orders?customerId=X` | —                        | customer's orders |

## Known gaps (closed by later phases)

These are intentional and called out so the lessons land:

- **No idempotency.** Two identical order POSTs create two orders. → Phase 2.
- **No caching.** Every product read hits Postgres. → Phase 2.
- **Single-instance locking only.** Pessimistic locks work within one DB; coordinating
  across services needs a distributed lock. → Phase 2 (Redis).
- **No auth, no rate limiting.** Anyone can call anything. → Phase 4.
- **Synchronous everything.** Order placement does all work inline; no events. → Phase 3.

## File map for this phase

```
backend/src/main/java/com/learn/ecommerce/
  EcommerceApplication.java        app entry point
  config/WebConfig.java            CORS for the React dev server
  common/exception/                domain exceptions + global handler
  product/                         Product entity, repo, service, controller, DTOs
  inventory/                       Inventory entity + locking repository
  order/                           Order + OrderItem entities, repo, service, controller, DTOs
backend/src/main/resources/
  application.yml                  datasource, JPA, Flyway, actuator config
  db/migration/V1,V2               schema + seed
frontend/src/
  api/client.js                    fetch wrapper
  pages/CatalogPage.jsx            browse + checkout
  pages/OrdersPage.jsx             order history
```
