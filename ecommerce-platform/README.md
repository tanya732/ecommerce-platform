# Learn-Commerce: A Production-Style E-Commerce Platform

A hands-on reference project for learning how real production systems work end to
end. The domain is a simple e-commerce store (products, inventory, orders), but
the goal isn't the domain — it's wiring up the **infrastructure and patterns**
that real backends rely on, one layer at a time, with each layer documented.

## Why this project exists

Most tutorials show one concept in isolation. Here every concept is added to the
*same* running system so you can see how caching, messaging, locking, security,
and observability actually interact. Each phase is independently runnable and has
its own deep-dive doc under [`docs/`](docs/).

## Tech stack (target end state)

| Concern              | Technology                                   |
|----------------------|----------------------------------------------|
| Backend              | Spring Boot 3 (Java 17)                       |
| Frontend             | React 18 + Vite                               |
| Relational DB        | PostgreSQL                                    |
| Document (NoSQL) DB  | MongoDB                                       |
| Cache / locks        | Redis                                         |
| Messaging            | Apache Kafka                                  |
| Metrics              | Micrometer → Prometheus → Grafana             |
| Logs                 | Logback JSON → Elasticsearch → Kibana         |
| Containers           | Docker / docker-compose                       |
| Orchestration        | Kubernetes (+ HPA autoscaling)                |
| Schema migrations    | Flyway                                        |

## Build roadmap

The project is built in phases. **All 6 phases are complete.**

| Phase | Focus | Concepts | Status |
|------:|-------|----------|--------|
| 1 | Core vertical slice | REST, JPA, transactions, layered architecture, optimistic + pessimistic locking, Flyway, Testcontainers | ✅ Done |
| 2 | Redis | Caching, cache invalidation, idempotency keys, distributed locks | ✅ Done |
| 3 | Kafka + MongoDB | Async messaging, transactional outbox, at-least-once + idempotent consumers, partitioning/ordering, CQRS read model | ✅ Done |
| 4 | Security | JWT auth (stateless), BCrypt, role-based + ownership authorization, rate limiting (Bucket4j over Redis) | ✅ Done |
| 5 | Observability | Micrometer→Prometheus→Grafana metrics, JSON logs→Filebeat→Elasticsearch→Kibana, Micrometer Tracing→Zipkin, trace-id correlation | ✅ Done |
| 6 | Containers & scaling | Multi-stage Dockerfiles, Kubernetes manifests, health probes, HPA autoscaling, Ingress, PodDisruptionBudget | ✅ Done |

## Repository layout

```
ecommerce-platform/
├── backend/            Spring Boot service
│   ├── src/main/java/com/learn/ecommerce/
│   │   ├── product/    Product catalog (entity, repo, service, controller, DTOs)
│   │   ├── inventory/  Stock levels + DB-level locking
│   │   ├── order/      Order placement + line items + CQRS projection
│   │   ├── auth/       Users, register/login, JWT issuance (Phase 4)
│   │   ├── security/   JWT filter, SecurityConfig, UserDetails (Phase 4)
│   │   ├── ratelimit/  Bucket4j token-bucket rate limiting (Phase 4)
│   │   ├── messaging/  Kafka config, outbox relay/poller (Phase 3)
│   │   ├── common/     Cross-cutting (exceptions, idempotency, locks)
│   │   └── config/     Web/CORS/cache config
│   └── src/main/resources/
│       ├── application.yml
│       └── db/migration/   Flyway SQL migrations
├── frontend/           React + Vite app (catalog + orders + auth) + Dockerfile/nginx
├── observability/      Prometheus, Grafana, Filebeat config (Phase 5)
├── k8s/                Kubernetes manifests: Deployments, Services, Ingress, HPA (Phase 6)
├── docs/               One deep-dive doc per phase
├── docker-compose.yml  Local infrastructure (grows each phase)
└── README.md
```

## Running Phase 1

> Requires Java 17, Maven, Node 18+, and Docker.

```bash
# 1. Start infrastructure (Postgres + Redis + Kafka + Mongo + Phase 5 observability)
docker compose up -d postgres redis kafka mongodb \
  prometheus grafana zipkin elasticsearch kibana filebeat

# 2. Run the backend (Flyway migrates + seeds on startup)
cd backend
mvn spring-boot:run        # serves http://localhost:8080

# 3. Run the frontend
cd ../frontend
npm install
npm run dev                # serves http://localhost:5173
```

Then open http://localhost:5173, add items to the cart, and place an order. Watch
stock decrement on the catalog. Check `http://localhost:8080/actuator/health`.

### Try the API directly

```bash
# List products
curl localhost:8080/api/products

# Log in (Phase 4) — the API is now authenticated
TOKEN=$(curl -s -X POST localhost:8080/api/auth/login \
  -H 'Content-Type: application/json' \
  -d '{"username":"demo-customer","password":"password"}' | jq -r .token)

# Place an order — customer is taken from the token, NOT the body
curl -X POST localhost:8080/api/orders \
  -H "Authorization: Bearer $TOKEN" \
  -H 'Content-Type: application/json' \
  -d '{"items":[{"productId":1,"quantity":2}]}'
```

## Observability UIs (Phase 5)

| Tool       | URL                     | What                                   |
|------------|-------------------------|----------------------------------------|
| Grafana    | http://localhost:3000   | Dashboards ("E-Commerce Backend Overview") |
| Prometheus | http://localhost:9090   | Raw metrics + PromQL                   |
| Zipkin     | http://localhost:9411   | Distributed traces                     |
| Kibana     | http://localhost:5601   | Logs (data view `ecommerce-logs-*`)    |

## Running on Kubernetes (Phase 6)

> Requires a local cluster (minikube/kind) with `metrics-server` + an ingress
> controller. On minikube: `minikube addons enable metrics-server ingress`.

```bash
# Build images and load them into the cluster
docker build -t ecommerce-backend:local ./backend
docker build -t ecommerce-frontend:local ./frontend
minikube image load ecommerce-backend:local ecommerce-frontend:local

# Deploy everything (namespace, config, infra, apps, ingress, HPA, PDB)
kubectl apply -k k8s/
kubectl -n ecommerce get pods -w

# Reach the app + watch the autoscaler
echo "127.0.0.1 ecommerce.local" | sudo tee -a /etc/hosts   # → http://ecommerce.local
kubectl -n ecommerce get hpa backend -w
```

See [docs/phase-6-docker-k8s.md](docs/phase-6-docker-k8s.md) for the full walkthrough.

## Documentation index

- [docs/00-architecture.md](docs/00-architecture.md) — overall architecture & principles
- [docs/phase-1-core.md](docs/phase-1-core.md) — Phase 1 deep dive
- [docs/phase-2-redis.md](docs/phase-2-redis.md) — Phase 2 deep dive (caching, idempotency, locks)
- [docs/phase-3-kafka-mongo.md](docs/phase-3-kafka-mongo.md) — Phase 3 deep dive (outbox, Kafka, CQRS)
- [docs/phase-4-security.md](docs/phase-4-security.md) — Phase 4 deep dive (JWT auth, roles + ownership, rate limiting)
- [docs/phase-5-observability.md](docs/phase-5-observability.md) — Phase 5 deep dive (metrics, structured logs, tracing)
- [docs/phase-6-docker-k8s.md](docs/phase-6-docker-k8s.md) — Phase 6 deep dive (Docker images, Kubernetes, HPA scaling)

> Note: the backend build requires network access to Maven Central. If `mvn`
> reports "Bad file descriptor" in a restricted/sandboxed shell, run it from a
> normal terminal.
