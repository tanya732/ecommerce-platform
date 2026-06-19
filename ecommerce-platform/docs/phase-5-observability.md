# Phase 5 — Observability: Metrics, Logs, Traces

**Goal:** be able to answer "is the system healthy, and if not, *why*?" without
SSH-ing into a box and tailing files. We add the **three pillars of
observability** and wire them together so a single request can be followed from
a dashboard spike → the exact log lines → the distributed trace.

| Pillar  | Question it answers           | Tooling here                                  |
|---------|-------------------------------|-----------------------------------------------|
| Metrics | "How much / how fast / how often?" | Micrometer → Prometheus → Grafana        |
| Logs    | "What exactly happened?"      | Logback JSON → Filebeat → Elasticsearch → Kibana |
| Traces  | "Where did the time go across services?" | Micrometer Tracing + Brave → Zipkin   |

The glue: every log line and every metric carries the same **traceId/spanId**,
so you can pivot between the three.

## The shape of it

```
                         scrape /actuator/prometheus (pull, 5s)
   ┌─────────────┐  ◀───────────────────────────────────  ┌────────────┐   ┌─────────┐
   │  Backend    │                                          │ Prometheus │──▶│ Grafana │
   │ (Micrometer)│  ──── spans (push) ───▶ ┌────────┐       └────────────┘   └─────────┘
   │             │                          │ Zipkin │
   │  logback →  │                          └────────┘
   │  app.json   │
   └──────┬──────┘
          │ tail file
          ▼
     ┌──────────┐   bulk index   ┌───────────────┐      ┌────────┐
     │ Filebeat │ ─────────────▶ │ Elasticsearch │ ◀──── │ Kibana │
     └──────────┘                └───────────────┘      └────────┘
```

## Pillar 1 — Metrics (Micrometer → Prometheus → Grafana)

**Micrometer** is a vendor-neutral metrics facade (think SLF4J, but for
metrics). Spring Boot auto-instruments a lot out of the box: HTTP server
timings, JVM memory/GC, datasource pool, Kafka client, cache hit ratios. The
`micrometer-registry-prometheus` dependency renders all of it at
`/actuator/prometheus`.

**Prometheus is pull-based:** it scrapes that endpoint on a schedule (see
`observability/prometheus/prometheus.yml`) and stores the result as time series.
It does *not* receive pushes — that's why the config lists the backend as a
target rather than the backend knowing about Prometheus.

**Grafana** queries Prometheus (PromQL) and draws the dashboards. We provision
the datasource and an overview dashboard from files
(`observability/grafana/provisioning` + `dashboards/`) so it comes up populated.

### Custom business metrics
Infra metrics tell you the JVM is fine; *business* metrics tell you orders are
flowing. In `OrderService` we register two counters:

- `orders.placed`  → Prometheus `orders_placed_total`
- `orders.rejected{reason="insufficient_stock"}` → `orders_rejected_total`

They're created in `@PostConstruct` so they exist at `0` before the first order
(otherwise a Grafana panel shows "No data" and looks broken).

### Histograms & percentiles
`management.metrics.distribution.percentiles-histogram.http.server.requests=true`
makes Micrometer publish histogram *buckets*. That lets Grafana compute
`histogram_quantile(0.95, …)` server-side — real p95/p99 latency, not a
client-side average that hides the tail.

### @Observed / @Timed
`OrderService.placeOrder` is annotated `@Observed(name="order.place")` and
`@Timed("order.place")`. `ObservabilityConfig` registers the `ObservedAspect`
and `TimedAspect` beans that make those annotations fire. The payoff:
`@Observed` produces **both** a timer (`order_place_seconds_*` in Prometheus)
**and** a span (in Zipkin) from one annotation.

## Pillar 2 — Structured logs (Logback JSON → Filebeat → Elasticsearch → Kibana)

Plain-text logs don't scale: grepping across many instances is painful and you
can't aggregate. So we emit **one JSON object per log line**.

- `logback-spring.xml` defines two appenders: a human-readable `CONSOLE` for dev
  and a `JSON` rolling file (`logs/app.json`) using `LogstashEncoder`. The JSON
  carries `level`, `logger`, `thread`, `service`, `stack_trace`, and the MDC
  `traceId`/`spanId` as first-class fields.
- **Filebeat** (`observability/filebeat/filebeat.yml`) tails `app.json`, parses
  each line as NDJSON, and bulk-indexes into Elasticsearch under
  `ecommerce-logs-YYYY.MM.dd`.
- **Kibana** searches/visualizes it. You filter like
  `service:ecommerce-backend AND level:ERROR` or pivot by `traceId`.

> The backend runs on the host (`mvn`) and writes `backend/logs/app.json`, which
> compose bind-mounts into the Filebeat container read-only.

## Pillar 3 — Distributed tracing (Micrometer Tracing + Brave → Zipkin)

A **trace** is the story of one request as it fans out across components; each
unit of work is a **span**. `micrometer-tracing-bridge-brave` auto-instruments
incoming HTTP, JDBC, RestTemplate, and Kafka, and **propagates** the trace id —
e.g. across the Kafka message from producer to the async consumer — so the
order-placement HTTP request and the downstream `OrderProcessingConsumer` work
appear under the *same* trace.

`zipkin-reporter-brave` ships finished spans to Zipkin (`/api/v2/spans`).
Sampling is `1.0` in dev (`management.tracing.sampling.probability`) so every
request is traced; production drops this to keep overhead low.

### The cross-pillar link
The logging pattern includes `%X{traceId}` / `%X{spanId}` (pulled from MDC,
populated by Micrometer Tracing). So the flow when debugging is:

1. Grafana: latency p99 spiked at 14:32.
2. Kibana: filter `level:ERROR` around 14:32 → find the failing request, copy its
   `traceId`.
3. Zipkin: paste the `traceId` → see exactly which span (DB? Kafka? downstream?)
   ate the time.

## What changed in the app

- `pom.xml` — added `micrometer-registry-prometheus`,
  `micrometer-tracing-bridge-brave`, `zipkin-reporter-brave`, `starter-aop`,
  `logstash-logback-encoder`.
- `application.yml` — expose `prometheus`, enable health probes + liveness/
  readiness, histogram buckets, tracing sampling + Zipkin endpoint, and a log
  pattern carrying trace ids.
- `logback-spring.xml` — console + JSON file appenders.
- `config/ObservabilityConfig.java` — `ObservedAspect` + `TimedAspect` beans.
- `order/OrderService.java` — custom counters, `@Observed`/`@Timed`, structured
  log lines.
- `docker-compose.yml` — Prometheus, Grafana, Zipkin, Elasticsearch, Kibana,
  Filebeat.
- `observability/` — Prometheus scrape config, Grafana provisioning + dashboard,
  Filebeat config.

## Running Phase 5

```bash
# 1. Start the observability stack (plus the infra from earlier phases)
docker compose up -d prometheus grafana zipkin elasticsearch kibana filebeat

# 2. Run the backend on the host so it writes logs/app.json and exposes metrics
cd backend && mvn spring-boot:run

# 3. Generate some traffic (log in + place a few orders), then explore:
#    Prometheus   http://localhost:9090   (try: rate(orders_placed_total[1m]))
#    Grafana      http://localhost:3000   "E-Commerce Backend Overview"
#    Zipkin       http://localhost:9411   search recent traces
#    Kibana       http://localhost:5601   create data view "ecommerce-logs-*"
```

**Kibana first-time setup:** Stack Management → Data Views → create
`ecommerce-logs-*` with `@timestamp` as the time field. Then Discover shows the
structured fields.

## What the test proves

`ObservabilityTest` (real Postgres + Redis) asserts `/actuator/prometheus` is
exposed and serving Micrometer output, and that placing an order makes the custom
`orders_placed_total` and `order_place_seconds` series appear.

## Deliberately left out

- No alerting rules (Alertmanager) — dashboards only.
- ES/Kibana run with security disabled and a single node — dev sizing, not prod.
- No log retention/ILM policy beyond Filebeat's daily index + Logback's 7-day
  file rotation.

→ Next: **Phase 6 — Docker + Kubernetes** (containerize the app, run it with the
HPA autoscaling on these very metrics).
