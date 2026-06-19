# Phase 6 — Docker + Kubernetes: Containerization & Scaling

**Goal:** package the app into images and run it on Kubernetes so it can
**scale horizontally** and **self-heal**. This is the payoff of every earlier
decision: because we pushed all shared state into Redis/Postgres/Kafka, the
backend is *stateless* and we can run many identical replicas behind one Service
and let an autoscaler add/remove them with load.

## Part 1 — Docker images

Both images are **multi-stage**: a fat builder stage compiles, a slim runtime
stage ships only the artifact. Smaller runtime images mean a smaller attack
surface and faster pulls when Kubernetes schedules a new pod.

### Backend (`backend/Dockerfile`)
- Stage 1 (`maven:3.9-eclipse-temurin-17`): copy `pom.xml` first and
  `dependency:go-offline` so the dependency layer is cached and only re-runs
  when the POM changes; then build with `-DskipTests` (tests need a Docker
  daemon for Testcontainers, which isn't available inside the image build).
- Stage 2 (`eclipse-temurin:17-jre-jammy`): JRE only, runs as a **non-root**
  user, and sets `-XX:MaxRAMPercentage=75.0` so the JVM sizes its heap to the
  pod's cgroup memory limit instead of the node's total RAM.

### Frontend (`frontend/Dockerfile`)
- Stage 1 (`node:20-alpine`): `npm run build` → static `dist/`.
- Stage 2 (`nginx:1.27-alpine`): serves the static bundle and **reverse-proxies
  `/api` → the `backend` Service** (`frontend/nginx.conf`). It also forwards
  `X-Forwarded-For` so the backend's rate limiter keys on the real client IP.
  The SPA fallback (`try_files … /index.html`) lets React Router own client-side
  routes.

```bash
# Build (tag :local to match the manifests)
docker build -t ecommerce-backend:local ./backend
docker build -t ecommerce-frontend:local ./frontend
```

## Part 2 — Kubernetes objects (and why each exists)

Everything lives under `k8s/`, numbered in apply order. `kubectl apply -k k8s/`
applies them all.

| Object | File | Role |
|--------|------|------|
| Namespace | `00-namespace.yaml` | Isolate + delete the whole app as a unit |
| ConfigMap + Secret | `01-config.yaml` | Non-secret config vs. credentials (12-factor split) |
| Infra Deployments+Services | `02-infra.yaml` | Postgres, Redis, Mongo, Kafka, Zipkin |
| Backend Deployment+Service | `03-backend.yaml` | The scalable stateless app |
| Frontend Deployment+Service | `04-frontend.yaml` | nginx-served React |
| Ingress | `05-ingress.yaml` | One external entrypoint, path-routed |
| HPA | `06-hpa.yaml` | Autoscale the backend on CPU |
| PodDisruptionBudget | `07-pdb.yaml` | Keep ≥1 backend pod during node drains |

### Config vs. Secret
`application.yml`'s `${DB_URL}`, `${REDIS_HOST}`, `${JWT_SECRET}`, etc. are fed
from a **ConfigMap** (plain config) and a **Secret** (credentials). Note a Secret
is only base64, *not* encrypted — fine for learning; production uses sealed
secrets / external secret managers / KMS.

### Services & DNS
Each component gets a **ClusterIP Service**. Kubernetes DNS resolves the Service
name (`postgres`, `redis`, `kafka`, `backend`, …) inside the cluster, which is
exactly what the ConfigMap values and nginx proxy target point at. Backend pods
are fronted by the `backend` Service, so the frontend and Ingress address the
fleet, not individual pods.

### Stateful infra caveat
The infra uses **Deployments + `emptyDir`** (ephemeral storage) to keep the
manifest approachable. That means **data is wiped on pod restart**. Real
deployments use **StatefulSets + PersistentVolumeClaims** for stable identity
and durable storage, or — more commonly — managed services outside the cluster.
This is called out so the learning trade-off is explicit.

## Part 3 — Health probes (self-healing)

The backend defines all three probe types (powered by the actuator health groups
we enabled in Phase 5):

- **livenessProbe** → `/actuator/health/liveness`. "Is the app wedged?" Failure
  ⇒ kill & restart the pod.
- **readinessProbe** → `/actuator/health/readiness`. "Can it serve traffic yet?"
  Failure ⇒ pull the pod out of the Service endpoints (no restart) so a
  warming-up or briefly-degraded pod receives no requests.
- **startupProbe** → guards a slow JVM boot; liveness/readiness don't start
  counting failures until startup passes, so cold starts aren't killed
  prematurely.

The distinction matters: confusing liveness with readiness causes restart loops
(killing a pod that was merely busy) or black-holed traffic (routing to a pod
that isn't ready).

## Part 4 — Horizontal scaling (the HPA)

`06-hpa.yaml` runs the backend between **2 and 10 replicas**, targeting **60%
CPU utilization**. Utilization is `usage / request`, which is *why*
`03-backend.yaml` sets `resources.requests.cpu: 250m` — without a request there's
no denominator and the HPA can't compute anything.

`behavior` tunes the dynamics: scale **up fast** (double allowed every 30s, short
stabilization window) to absorb spikes, scale **down slow** (≤1 pod/min, 5-min
window) to avoid flapping on bursty traffic.

This works **only because the backend is stateless**:
- sessions → none (stateless JWT, Phase 4)
- rate-limit buckets → Redis (Phase 4)
- idempotency keys + distributed locks → Redis (Phase 2)
- cache → Redis (Phase 2)
- event ordering / exactly-once-ish → Kafka partitions + idempotent consumers (Phase 3)

Any replica can serve any request, so adding pods adds capacity with no
coordination.

> **Prereqs on a local cluster:** `metrics-server` (HPA reads CPU) and an ingress
> controller. On minikube: `minikube addons enable metrics-server ingress`.

## Running it

```bash
# 1. Build images
docker build -t ecommerce-backend:local ./backend
docker build -t ecommerce-frontend:local ./frontend

# 2. Make the images visible to the cluster (minikube example)
minikube image load ecommerce-backend:local
minikube image load ecommerce-frontend:local

# 3. Apply everything
kubectl apply -k k8s/

# 4. Watch it come up
kubectl -n ecommerce get pods -w

# 5. Reach the app
echo "127.0.0.1 ecommerce.local" | sudo tee -a /etc/hosts
minikube tunnel            # in another terminal, if needed
# → http://ecommerce.local

# 6. Watch the autoscaler react to load
kubectl -n ecommerce get hpa backend -w
# generate load against /api/products, then watch replicas climb
```

## What's new in this phase

- `backend/Dockerfile`, `backend/.dockerignore`
- `frontend/Dockerfile`, `frontend/nginx.conf`, `frontend/.dockerignore`
- `k8s/` — namespace, config/secret, infra, backend, frontend, ingress, HPA,
  PDB, and a `kustomization.yaml`.

No application *code* changed: the app was already env-driven (Phase 1–5), which
is exactly what made it container/k8s-ready without modification.

## Deliberately left out

- Infra as ephemeral Deployments, not StatefulSets/managed DBs (see caveat).
- No TLS on the Ingress, no NetworkPolicies, no resource quotas.
- Single Kafka broker (replication factor 1) — not HA.
- Images tagged `:local`; a real pipeline pushes to a registry with immutable
  tags and uses a GitOps/CD tool to roll them out.

---

🎉 **This completes the 6-phase build.** The system now spans REST + relational
persistence (1), Redis caching/idempotency/locks (2), Kafka + Mongo CQRS (3),
JWT security + rate limiting (4), full-stack observability (5), and containerized
horizontal scaling on Kubernetes (6).
