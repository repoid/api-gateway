# API Gateway Performance-Testing Environment

Self-contained benchmarking harness for the ATM gateway. It runs an
**independent** Compose stack (`atm-gateway-perf`) that reuses the existing
runtime image `atm-gateway:25` **unchanged** — every performance-only setting
is passed as an environment override. The production-shaped root
`compose.yaml`, gateway Dockerfiles, POMs, Java sources and production config
are never touched.

```
┌────────────┐   HTTPS (self-signed TEST keystore)   ┌──────────────────────┐
│  k6 load   │ ─────────────────────────────────────▶ │ atm-gateway:25       │
│  generator │ ◀───────────────────────────────────── │ (image unmodified)   │
└────────────┘        results/<ts>-<scenario>-<sha>/  └──────────┬───────────┘
                                                                 │ cleartext HTTP
                                                                 ▼
┌────────────┐  scrape /actuator/prometheus (HTTPS)  ┌──────────────────────┐
│ Prometheus │ ◀───────────────────────────────────── │ upstream-simulator    │
│  (1s)      │ ─────────────────────────────────────▶ │ (Go; latency/error    │
└─────┬──────┘                                       │  injection, /metrics) │
      ▼                                              └──────────────────────┘
┌────────────┐
│  Grafana   │  provisioned dashboard: atm-gateway-perf
└────────────┘
```

## Prerequisites

- Docker with Compose v2; the `atm-gateway:25` image present locally
  (build it from the repo root as usual — this environment does not build it).
- `curl` and `jq` recommended (`jq` is used by `run.sh stats/check/manifest`;
  a python3 fallback exists for the manifest).
- k6 **inside a container** by default (`grafana/k6:latest`, verified locally
  as v2.4.0). Host k6 is optional (`run.sh k6 <scenario> --external`).
- No host Go toolchain needed: simulator tests run inside the image build.

## Quick start

```bash
cd performance
./run.sh build          # build the Go upstream-simulator image
./run.sh up             # start gateway + simulator + prometheus + grafana
./run.sh check          # verify health, actuator, scrape targets, metrics
./run.sh k6 smoke       # single-request correctness check
```

Endpoints (all bound to 127.0.0.1):

| Component  | URL                                          | Credentials |
|------------|----------------------------------------------|-------------|
| Gateway    | `https://127.0.0.1:8443` (`ATM_HTTPS_PORT`) | —           |
| Prometheus | `http://127.0.0.1:9090` (`PROM_HOST_PORT`)  | —           |
| Grafana    | `http://127.0.0.1:3000` (`GRAFANA_HOST_PORT`) | admin/admin |
| Simulator  | `http://127.0.0.1:8081` (`SIM_HOST_PORT`)   | —           |

Tear down with `./run.sh down` (add `--volumes` to drop Prometheus/Grafana
data).

## Configuration

Copy `.env.example` to `.env` (git-ignored) and adjust. Everything has a
working default, so the stack runs without a `.env` file. Key knobs:

- `ATM_GATEWAY_IMAGE` — runtime image (default `atm-gateway:25`).
- `SIM_*` — simulator behavior: base latency, jitter, seed, deterministic
  mode, payload size, status/error injection (`SIM_ERROR_RATE`,
  `SIM_ERROR_MODE=status|drop`).
- `K6_*` — load levels, route, thresholds (see below).
- `PROMETHEUS_IMAGE` / `GRAFANA_IMAGE` / `K6_IMAGE` — tool image pins.

## Benchmark profiles

Heap percentage is configurable per profile via `-XX:MaxRAMPercentage`
(`JAVA_TOOL_OPTIONS` in compose.yaml; `./run.sh profile <X>` writes the
values below into `.env`). These are **experimental starting points, not
production-optimal settings**.

| Profile | Memory limit | CPUs | MaxRAMPercentage | Heap (approx.) | Reservation |
|---------|-------------|------|------------------|----------------|-------------|
| A       | 2 GiB       | 2    | 60%              | 1.2 GiB        | 1 GiB       |
| B       | 4 GiB       | 2    | 70%              | 2.8 GiB        | 2 GiB       |
| C       | 8 GiB       | 2    | 75%              | 6 GiB          | 4 GiB       |
| D       | 8 GiB       | 4    | 75%              | 6 GiB          | 4 GiB       |
| E       | 8 GiB       | 4    | 85%              | 6.8 GiB        | 4 GiB       |
| F       | 8 GiB       | 4    | 90%              | 7.2 GiB        | 4 GiB       |
| G       | 4 GiB       | 2    | 75%              | 3 GiB          | 2 GiB       |

Profile E is identical to Profile D except for the heap percentage: 85% of
the 8 GiB limit targets ~6.8 GiB maximum heap, leaving ~1.2 GiB of the
container budget for non-heap memory (metaspace, thread stacks, code cache,
direct buffers, GC overhead). The intended D-versus-E comparison isolates the
effect of heap percentage under identical memory and CPU limits. **85% is an
aggressive experimental setting, not a production recommendation**; whether it
is safe under heavy workloads has not been established.

Profile F is the **aggressive maximum-performance experimental profile**: the
same 8 GiB / 4 CPU limits as D and E, 90% heap (~7.2 GiB), and a
10,000-connection outbound pool per origin (`ATM_POOL_MAX_CONNECTIONS=10000`;
in this harness all upstreams are one origin, so it is the total pool). Pool
acquire timeout remains the application default of 5000 ms
(`application.yml`; not overridden). **Starting F successfully does not make
it safe** — whether it works well under load must be measured.

Profile G is the **per-node candidate for a potential two-node production
deployment**: half the resources of D (4 GiB memory limit / 2 CPUs, 2 GiB
reservation), 75% heap (~3 GiB maximum), and a 6,000-connection outbound pool
instead of the 4,000 application default (`ATM_POOL_MAX_CONNECTIONS=6000`;
one origin in this harness, so it is the total pool). Acquire timeout stays
at the 5000 ms application default and `nofile` stays at 65,536. **G-control**
is the identical 4 GiB / 2 CPU / 75% heap setup with the default 4,000 pool,
so a G-versus-G-control comparison isolates the effect of the pool size.
With a 75% heap target on a 4 GiB limit, ~1 GiB of the container budget is
left for non-heap memory (metaspace, thread stacks, code cache, direct
buffers, GC overhead) — native-memory headroom is the main risk to watch
under load, and a successful benchmark alone does not establish production
safety.

```bash
./run.sh profile C
docker compose -f compose.yaml up -d --force-recreate gateway
```

The outbound connection pool size is **per remote host:port, not global**.
In this performance harness, `compose.yaml` maps **every** upstream URL
(`ATM_*_BASE_URL`) to a single simulator origin (`http://upstream-simulator:8080`),
so the gateway holds **one** pool: Profiles A–E and G-control cap it at 4,000,
Profile F at 10,000 and Profile G at 6,000 — that value is the harness's total
outbound ceiling. F and G raise the per-origin ceiling so pool saturation,
pending acquisitions and acquire timeouts can be observed under load.
`./run.sh profile <X>` also rewrites `ATM_POOL_MAX_CONNECTIONS` (4000 for
A–E and G-control, 10000 for F, 6000 for G), so switching profiles never
leaks the previous pool size. The 16-run pool matrix is deferred by design.

**Application deployment (not this harness):** production/dev routing can
define up to nine distinct upstream origins, and each origin gets its own
pool. A nine-origin deployment at 10,000 per origin would mean a theoretical
aggregate of 9 × 10,000 = **90,000 connections**, which exceeds the
container's **65,536** `nofile` ulimit and is **not** supported. Do not apply
that 90,000 figure to the performance harness — the harness has one origin.

**Measured (2026-12-30, `ramping-vus` probes against the dev routing):** the
per-origin pool ceiling is not the binding constraint at realistic load.
Three paired runs of Profile D and Profile F at 3,000 VUs (identical shape:
100 → 1,000 → 3,000 → 0 VUs over 120 s) each completed with zero request
failures and zero gateway restarts. Throughput and latency were
indistinguishable between profiles — D mean 11,851 req/s / p95 214 ms vs F
mean 11,769 req/s / p95 218 ms, differences well inside run-to-run variance
(n = 3 per profile). CPU saturated at the 4-core limit in every run, while
the pool peaked at only ~1.9–2.1k connections under both profiles (caps
4,000 / 10,000), pending acquisitions stayed transient (≤ 21 in a single 5 s
sample) and file descriptors peaked near 5.2k of 65,536. Under the 6,000-VU
stress shape (2,000 → 6,000 → 0) both profiles became CPU-bound with ~0.1%
client-side 60 s timeouts (D: 0.11%, F: 0.09%) and no gateway-side
pool/acquire/OOM errors; the pool peaked at ~2.3k under F. Heap usage peaked
below 1 GiB of the 6.4–7.2 GiB maxima in all tested profiles, so neither the
90% heap setting nor native memory behaviour at heap-max scale is verified by
these probes. Raising the ceiling to 12,000/16,000 is **not justified by
current evidence**: the pool would have to bind before CPU does, and neither
probe came close. Re-measure before changing the ceiling.

**Measured — Profile G vs G-control (2026-12-30, six alternating paired
runs):** Three runs per profile at 4 GiB / 2 CPUs / 75% heap (identical 120 s
ramping-VU shape 100 → 1,000 → 3,000 → 0 VUs), artifacts
`results/20261230T131427Z-ramp-up-3ed57c5`, `…T131930Z…`, `…T132433Z…`,
`…T132936Z…`, `…T133439Z…`, `…T133942Z…` (order: G-control, G, G,
G-control, G, G-control; all at commit `850856a` except the first, `3ed57c5`
with a dirty tree — the pre-commit profile smoke). Every run completed with
zero request failures, zero dropped iterations and zero gateway restarts.
Throughput was indistinguishable — G-control mean 5,650 req/s (range
5,505–5,810) vs G mean 5,617 req/s (range 5,392–5,911), ranges overlap — and
p95 means were 263 ms vs 275 ms with overlapping per-run values; n = 3 per
profile establishes no significant difference in either direction. CPU
saturated at the 2-core limit in every run while the pool peaked at only
~1.3–1.5k connections under both ceilings (4,000 / 6,000); pending
acquisitions stayed ≤ 7 in a single 5 s sample and no acquire timeouts or OOM
events occurred. Heap peaked below ~0.95 GiB of the 3 GiB maximum and RSS
below ~1.5 GiB of 4 GiB; direct-buffer gauges export no data, so
native-memory behaviour at heap-max scale remains unverified. FD peaks were
~3.9–4.6k of 65,536. The 6,000 ceiling is a cap, not a preallocation: it
consumed no measured resources and delivered no measurable throughput gain
under this workload. For a two-node 4 GiB / 2 CPU deployment, G (6,000) is
the recommended candidate because it matches G-control's performance at no
measured cost while retaining headroom for higher upstream latency or
concurrency growth; the nine-origin theoretical aggregate (9 × 6,000 = 54,000)
fits within `nofile` 65,536 but leaves ~11.5k descriptors for inbound
connections and overhead, and multi-origin behaviour is unvalidated. Neither
profile is production-ready: the harness uses a single synthetic origin, 10 ms
synthetic latency and 256 B payloads, and multi-origin, TLS/ALPN and two-node
failover testing remain outstanding. k6 v2.4.0 summaries do not export p99.

## k6 scenarios

Run via `./run.sh k6 <scenario>` (container mode, gateway reached as
`https://gateway:8443` inside the compose network) or `--external` with host
k6 against `https://127.0.0.1:8443`.

| Scenario   | Executor                     | Default shape                          | Purpose |
|------------|------------------------------|----------------------------------------|---------|
| smoke      | 1 VU, 1 iteration            | —                                      | correctness |
| baseline   | fixed VUs (2), 1m            | —                                      | reference numbers |
| ramp-up    | ramping-arrival-rate         | 30s@50 → 30s@200 → 30s@0 rps           | find the knee |
| sustained  | constant-arrival-rate        | 50 rps for 5m                          | stability |
| spike      | ramping-arrival-rate         | 10 → 500 → 10 rps bursts               | burst behavior |
| stress     | ramping-arrival-rate         | 200 → 1000 rps in 200 rps steps        | breaking point |

TLS verification is skipped with the k6 CLI flag `--insecure-skip-tls-verify`
(scoped to this environment's bundled TEST keystore; the per-request param
alone is ignored by k6 v2.x). Result files are written as the invoking user
(`compose run -u`).

Override per run via `.env` or shell env (all optional; names match the
scripts exactly): `K6_ROUTE`, `K6_METHOD`, `K6_EXPECTED_STATUS`,
`K6_PAYLOAD_BYTES`, `K6_REQUEST_TIMEOUT` (default `60s`), `K6_VUS`,
`K6_ITERATIONS` (smoke), `K6_DURATION` (baseline/sustained), `K6_RATE`
(sustained), `K6_START_VUS`, `K6_PREALLOCATED_VUS`, `K6_MAX_VUS` (ramping
executors), `K6_EXECUTOR`, `K6_RAMP_STAGES`, `K6_SPIKE_STAGES`,
`K6_STRESS_STAGES`, `K6_THRESHOLD_P95_MS`, `K6_THRESHOLD_FAIL_RATE`.
Example: `K6_RATE=200 K6_DURATION=10m ./run.sh k6 sustained`.

**Stress and any sustained/high-rate runs require explicit owner
authorization** — they are not part of the default verification flow.

Routes exercised by default: `/webatm/post-service` (POST). Other routable
paths (see `atm-gateway/src/main/resources/route.yml`) can be targeted with
`K6_ROUTE`; the simulator answers every path.

## Results and run manifests

Every `run.sh k6` invocation writes to `results/<UTC-ts>-<scenario>-<gitsha>/`:

- `summary.json` — k6 summary export (latency percentiles, RPS, checks).
- `k6.log` — full k6 output.
- `manifest.json` — reproducibility record: git SHA/branch/dirty; workload
  (scenario, executor, route, method, payload size, expected status, request
  timeout, rate/duration/VUs/iterations, ramp/spike/stress stages,
  thresholds); image refs **plus** Docker image IDs and registry `RepoDigests`
  (recorded separately — locally-built images have no repo digest), tool
  versions; profile limits including the effective heap percentage (values
  resolved from `.env`); pool size; full simulator config (latency, jitter,
  seed, deterministic, payload, status, error rate/status/mode, logging,
  sample cap); host CPU/RAM and Docker version.

`results/*` is git-ignored (only `results/.gitkeep` is tracked). Refresh a
manifest with `./run.sh manifest [dir]`. Simulator-side percentiles:
`./run.sh stats` (reservoir sample, `/__sim/stats`).

## Observability

- **Metrics opt-ins**: `SPRING_CLOUD_GATEWAY_SERVER_WEBFLUX_METRICS_ENABLED`
  and `..._HTTPCLIENT_POOL_METRICS` default to `false` in Spring Cloud
  Gateway 5.1.0; compose.yaml enables both.
- **Gateway timer**: `spring.cloud.gateway.requests` → Prometheus
  `spring_cloud_gateway_requests_seconds_*` (tags: routeId, routeUri, status,
  outcome, exception).
- **Pool gauges** (six registered in Reactor Netty): total / active / idle /
  max / max.pending / pending connections →
  `reactor_netty_connection_provider_{total,active,idle,max,max_pending,pending}_connections`.
  Note: pools are created lazily per origin, so these gauges only appear
  **after the first routed request**. `run.sh check` issues one probe request
  through the default route before asserting all six gauge names, so it does
  not need a prior smoke run.
- **Prometheus** scrapes every 1s; retention 6h (`PROM_RETENTION`). The
  `insecure_skip_verify: true` TLS setting is scoped to this test stack and
  the image's bundled TEST keystore only. It also runs with
  `--web.enable-remote-write-receiver` so k6 can push its own metrics to
  `/api/v1/write`.
- **k6 → Prometheus remote write**: every `run.sh k6` run pushes load-generator
  metrics via the `experimental-prometheus-rw` output (deprecated in k6 v2.4,
  removed in v3 — `opentelemetry` is the migration path). k6 ignores the
  `url=` CLI param, so the target is set through `K6_PROMETHEUS_RW_SERVER_URL`
  (compose: `http://prometheus:9090/api/v1/write`; external mode:
  `http://127.0.0.1:9090/api/v1/write`). Set `K6_PROM_REMOTE_WRITE=off` to
  skip the output. Trend stats default to
  `avg,min,max,med,p(90),p(95),p(99)` (`K6_PROM_RW_TREND_STATS`; k6 accepts
  only these names — bare `95`/`p95`/`median` are rejected), exported as
  `k6_http_reqs_total`, `k6_http_req_duration_{avg,min,max,med,p90,p95,p99}`,
  `k6_http_req_{waiting,connecting,sending,receiving,blocked,tls_handshaking}_p*`,
  `k6_checks_rate`, `k6_iterations_total`, `k6_data_{received,sent}_total`.
- **Grafana** dashboard `ATM Gateway - Performance` is provisioned
  automatically (folder *Performance*) with six sections: **Load Generator
  (k6)** (request rate, latency percentiles, connection-time breakdown,
  throughput/iterations/checks), **Gateway HTTP Performance**, **Connection
  Pool**, **JVM and Garbage Collection**, **Container Resources**, **Upstream
  Simulator**. A `routeId` template variable filters the gateway panels.
  Caveats: the gateway timer exports only `_count/_sum/_max` (no histogram
  buckets), so gateway percentiles are unavailable server-side — the dashboard
  shows mean + max instead (k6 provides client-side percentiles); and there is
  **no cAdvisor** (no usable image on this cgroup v2 host), so the Container
  Resources section uses the gateway JVM's own `process_*` metrics (JVM is
  PID 1 in the container).

## Simulator

`upstream-simulator/` is a stdlib-only Go service:

- Answers **every** path the gateway routes to (catch-all `/`), with
  configurable latency, payload size, status and error injection.
- `/healthz`, `/metrics` (Prometheus), `/__sim/stats` (JSON percentiles),
  `/__sim/reset`.
- Echoes/generates `X-Correlation-ID` so k6, gateway and simulator
  observations can be tied to one request.
- `SIM_DETERMINISTIC=true` fixes latency and injects errors on a cumulative
  (Bresenham-style) schedule that tracks the configured rate exactly within
  one request — the injected error *sequence* is reproducible for a given
  rate. Measured end-to-end latency still varies with gateway/JVM/host
  timing; deterministic mode does **not** guarantee identical measured
  latency across runs.
- Tests: `docker compose -f compose.yaml build upstream-simulator` runs
  `go vet`-clean tests inside the build stage (no host Go needed).

## Known limitations

1. **No HTTP/2 / TLS-ALPN testing**: upstreams are reached over cleartext
   HTTP (Reactor Netty does not negotiate h2c), so outbound HTTP/2 behavior
   cannot be validated here. Gateway ingress is HTTPS with the bundled
   self-signed TEST certificate — nothing in this environment is
   security-grade.
2. **Lazy pool metrics**: connection-pool gauges appear only after first
   traffic per origin (`run.sh check` works around this with a probe request).
3. **Single-node harness**: results are host-specific; record the manifest
   with every run and compare manifests, not just numbers.
4. **Image pins**: `grafana/k6:v2.4.0` and `prom/prometheus:v3.17.0` tags
   could not be resolved through the local registry mirror, so defaults use
   `latest`; verified versions/digests are recorded per run in
   `manifest.json`.

## Verification checklist (first run)

```bash
./run.sh build && ./run.sh up
./run.sh check                 # enforces: healthy container, actuator, targets UP,
                               # simulator; probes the route, then asserts the
                               # gateway timer + all six pool gauges. Exits
                               # non-zero and prints FAIL lines on any problem.
./run.sh k6 smoke              # 3/3 checks pass (status, exact correlation-ID
                               # echo, non-empty body); results dir created
./run.sh stats                 # simulator saw the request
```

From here, calibrate load gradually (baseline → ramp-up) before any sustained
or stress run, and always record `manifest.json` alongside results.