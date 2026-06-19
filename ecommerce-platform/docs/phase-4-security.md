# Phase 4 — Security + Rate Limiting

**Goal:** put a real authentication and authorization layer in front of the API,
and protect it from abuse with rate limiting. Until now any caller could place an
order *as anybody* by sending a `customerId` in the body. That's the hole this
phase closes.

Two big ideas:

1. **Stateless JWT auth** — who are you, proven by a signed token.
2. **Authorization** — what you're allowed to do (role-based + ownership), plus
   **rate limiting** to cap how often you can do it.

## The shape of a request after Phase 4

```
                         ┌──────────────── Spring Security filter chain ───────────────┐
  HTTP request           │                                                             │
  Authorization:  ──────▶│  JwtAuthenticationFilter   RateLimitFilter   Authorization  │──▶ Controller
  Bearer <jwt>           │  parse+verify token →       token bucket →    URL rules +    │    (Authentication
                         │  set SecurityContext        429 if empty      @PreAuthorize  │     in context)
                         └─────────────────────────────────────────────────────────────┘
```

- No token, or a bad/expired one → `SecurityContext` stays empty → protected
  endpoints answer **401**.
- Valid token, wrong role → **403**.
- Too many requests → **429**.

## Concept 1 — Stateless authentication with JWT

A **JWT** is a signed, self-contained token carrying claims (here: `sub` =
username, `role`, `iss`, `exp`). The server signs it with a secret (HS256) at
login and *verifies the signature* on every later request. Nothing is stored
server-side — any instance can validate any token. That statelessness is what
lets us run many backend replicas in Phase 6 without a shared session store.

- **Issuing** — `JwtService.issueToken(username, role)` on register/login.
- **Verifying** — `JwtService.parse()` checks signature + issuer + expiry.
- **Wiring it in** — `JwtAuthenticationFilter` (a `OncePerRequestFilter`) reads
  `Authorization: Bearer <token>`, parses the claims, and puts a
  `UsernamePasswordAuthenticationToken` (with authority `ROLE_<role>`) into the
  `SecurityContext`. From there, standard Spring Security takes over.

> **Signed ≠ encrypted.** The payload is only base64 — readable by anyone. Never
> put secrets in a JWT. The signature guarantees integrity, not confidentiality.

**Trade-off:** you can't easily revoke a JWT before it expires, so we keep TTL
short (`app.security.jwt.access-token-ttl-minutes`, default 60). A production
system adds refresh tokens and/or a denylist.

### Passwords
Stored only as **BCrypt** hashes (`PasswordEncoder` bean). BCrypt is adaptive and
salted, so identical passwords hash differently and brute-forcing is expensive.
The seed users in `V4__users.sql` (`admin`, `demo-customer`) both have the BCrypt
hash of `password`.

## Concept 2 — Authorization: roles + ownership

Two complementary layers:

- **Role-based, at the URL** (`SecurityConfig`): `GET /api/products/**` and
  `/api/auth/**` are public; `POST /api/products/**` needs `ROLE_ADMIN`;
  everything else needs authentication.
- **Method-level** (`@EnableMethodSecurity` + `@PreAuthorize("hasRole('ADMIN')")`
  on `ProductController.create`) — defense in depth, enforced right at the
  handler even if a URL rule is ever loosened.

### Ownership — identity comes from the token, never the body
The most important change: `OrderController` no longer trusts a `customerId` in
the request. It reads `Authentication.getName()` (the JWT subject) and passes
*that* to the service. `CreateOrderRequest` lost its `customerId` field entirely.

`OrderService.findById(id, requesterId, isAdmin)` enforces that a non-admin can
only read their **own** order — and throws **404, not 403**, so the API doesn't
leak whether someone else's order id exists. The CQRS read side
(`OrderViewController`) applies the same rule. Admins may pass `?customerId=` to
view anyone; regular users' parameter is ignored.

## Concept 3 — Rate limiting (Bucket4j, distributed via Redis)

The **token bucket** algorithm: each client has a bucket that refills at a steady
rate up to a capacity. Every request consumes one token; an empty bucket → **429
Too Many Requests**. Bursts up to the capacity are allowed, sustained rate is
capped.

- `RateLimiterService` builds buckets on a Bucket4j `LettuceBasedProxyManager`
  backed by the same Redis as Phase 2 — so the limit is **shared across all
  backend instances**, not per-process.
- `RateLimitFilter` keys the bucket by user (`rl:user:<name>`) when
  authenticated, otherwise by client IP (`rl:ip:<ip>`, `X-Forwarded-For` aware).
  Authenticated callers get a larger bucket than anonymous ones (configured under
  `app.ratelimit`). `/actuator/**` is exempt.

## Why these filter positions matter

In `SecurityConfig` the order is deliberate:

```
addFilterBefore(jwtFilter,  UsernamePasswordAuthenticationFilter)
addFilterAfter (rateLimitFilter, JwtAuthenticationFilter)
```

The JWT filter runs **first** so that by the time the rate-limit filter runs we
already know *who* the caller is and can give authenticated users their own
(more generous) bucket instead of lumping everyone onto a shared IP limit.

## Endpoints added

| Method | Path                | Auth        | Purpose                          |
|-------:|---------------------|-------------|----------------------------------|
| POST   | `/api/auth/register`| public      | create user, returns a JWT       |
| POST   | `/api/auth/login`   | public      | exchange credentials for a JWT   |

Behavioral changes:

- `POST /api/orders` — customer derived from token; body is just `items`.
- `GET /api/orders` / `GET /api/orders/{id}` — own orders only (admin: any).
- `GET /api/order-views*` — same ownership rule on the read model.
- `POST /api/products` — `ROLE_ADMIN` only.

## Trying it

```bash
# 1. Log in as the seeded admin
TOKEN=$(curl -s -X POST localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"admin","password":"password"}' | jq -r .token)

# 2. Create a product (admin-only)
curl -X POST localhost:8080/api/products \
  -H "Authorization: Bearer $TOKEN" -H 'Content-Type: application/json' \
  -d '{"name":"Widget","description":"d","price":"9.99","sku":"W-1","availableQuantity":10}'

# 3. Register + order as a customer (note: no customerId in the body)
CUST=$(curl -s -X POST localhost:8080/api/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"username":"shopper","password":"password123"}' | jq -r .token)

curl -X POST localhost:8080/api/orders \
  -H "Authorization: Bearer $CUST" -H 'Content-Type: application/json' \
  -d '{"items":[{"productId":1,"quantity":2}]}'

# 4. Anonymous write is rejected (401)
curl -i -X POST localhost:8080/api/orders \
  -H 'Content-Type: application/json' -d '{"items":[]}'
```

## What the test proves

`SecurityAndAuthTest` runs the full filter chain via MockMvc against real
Postgres + Redis: anonymous calls to protected endpoints get 401, the public
catalog is readable, register/login yield a working token, only the admin can
create products (user → 403), and bad credentials → 401.

## Files added/changed

- `auth/` — `Role`, `User`, `UserRepository`, `AuthService`, `AuthController`,
  `dto/AuthDtos`.
- `security/` — `JwtService`, `AppUserDetailsService`,
  `JwtAuthenticationFilter`, `SecurityConfig`.
- `ratelimit/` — `RateLimiterService`, `RateLimitFilter`.
- `db/migration/V4__users.sql` — users table + seeded admin/demo-customer.
- Changed: `OrderController`, `OrderService`, `OrderDtos` (dropped `customerId`),
  `OrderViewController`, `ProductController` (`@PreAuthorize`),
  `ApiExceptions`/`GlobalExceptionHandler` (401/403).
- Frontend: `auth/AuthContext`, `pages/LoginPage`, token-aware `api/client.js`,
  route guard + nav in `main.jsx`.

## What's still missing (deliberately)

- No refresh tokens / token revocation — short TTL only.
- Secret is a dev default in `application.yml`; real deploys inject `JWT_SECRET`.
- No CSRF (we're a stateless token API, not cookie-based) and no CORS hardening
  beyond the dev proxy.

→ Next: **Phase 5 — Observability** (metrics, dashboards, structured logs).
