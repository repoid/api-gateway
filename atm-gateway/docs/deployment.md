# Docker Compose Deployment Reference (DevOps)

This document is the **DevOps deployment reference** for the ATM Gateway using the
root-level [`compose.yaml`](../../compose.yaml). It explains resource allocation,
JVM/container memory sizing, outbound connection-pool capacity, TLS secret
provisioning, upstream configuration, graceful shutdown, monitoring, and the
load-testing plan required to turn the **provisional** values in this reference
into benchmark-validated production values.

> **Scope:** this is a deployment reference for the **existing** runtime image
> (`atm-gateway:25`, built by [`atm-gateway/Dockerfile`](../Dockerfile)). It does
> **not** replace the Dockerfiles, does not change the image architecture, and does
> not change any application configuration. Image build instructions remain in
> [README → Docker](../README.md#docker).

> **Provisional values warning:** every numeric resource value in `compose.yaml`
> (2 GiB memory limit, 1 GiB reservation, 50 % heap, 2 CPUs, 65536 file descriptors,
> 4000-connection-per-origin pool, 75 s stop grace period) is an **unvalidated
> starting point**. None of them is benchmark-validated for production traffic.
> Re-size them with the load-testing plan in [§ Benchmarking](#benchmarking-plan)
> before production sign-off.

## Contents

1. [Quick start](#quick-start)
2. [Required and optional environment variables](#required-and-optional-environment-variables)
3. [JVM memory sizing](#jvm-memory-sizing)
4. [Container memory sizing](#container-memory-sizing)
5. [Memory sizing scenarios (2, 4, 8 GiB)](#memory-sizing-scenarios-2-4-8-gib)
6. [CPU and file-descriptor configuration](#cpu-and-file-descriptor-configuration)
7. [TLS secret provisioning](#tls-secret-provisioning)
8. [Upstream configuration](#upstream-configuration)
9. [Outbound connection pools: capacity and limits](#outbound-connection-pools-capacity-and-limits)
10. [Graceful shutdown](#graceful-shutdown)
11. [Health checks](#health-checks)
12. [Streaming, large transfers, and heap](#streaming-large-transfers-and-heap)
13. [Monitoring recommendations](#monitoring-recommendations)
14. [Benchmarking plan](#benchmarking-plan)
15. [Adjusting resources after load testing](#adjusting-resources-after-load-testing)
16. [Assumptions and limitations](#assumptions-and-limitations)

## Quick start

Prerequisites:

- The runtime image exists locally (build sequence in
  [README → Docker → Image build sequence](../README.md#image-build-sequence)):

  ```bash
  docker build -f Dockerfile -t api-gateway-build:25 .
  docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .
  ```

- A production PKCS12 keystore file on the Docker host (see
  [TLS secret provisioning](#tls-secret-provisioning)).
- Docker Compose v2 (`docker compose version` → v2.x; validated here with 5.8.1).

Operational commands:

```bash
# 1. Validate the file and inspect the fully resolved configuration.
#    Fails fast if any required variable is missing (see next section).
docker compose config

# 2. Start the gateway in the background.
docker compose up -d

# 3. Check status — the HEALTH column reflects the image's Docker HEALTHCHECK
#    (starting -> healthy / unhealthy).
docker compose ps

# 4. Follow logs (JVM options pickup line, startup, graceful shutdown).
docker compose logs -f atm-gateway

# 5. Live resource usage (mem usage vs the 2 GiB limit, CPU vs the 2-CPU limit).
docker stats atm-gateway

# 6. Stop (SIGTERM, up to 75 s grace) and remove containers/network.
docker compose down
```

Configuration values come from the shell environment or a `.env` file next to
`compose.yaml` (Compose reads `.env` automatically; `.env` is git-ignored). Keep
secrets out of the repository — never commit `compose.yaml` overrides containing
passwords, and never commit `.env`.

## Required and optional environment variables

`compose.yaml` uses Compose **required-variable checks** (`${VAR:?message}`) for
production-essential configuration: `docker compose config` (and therefore `up`)
fails immediately with an explicit message when one is missing, instead of silently
falling back to the development defaults baked into `application.yml`.

### Required (no default — deployment fails without them)

| Variable | Purpose | Example |
|---|---|---|
| `ATM_SIP_BASE_URL` | SIP ISO 8583 + NAJI + Paya upstream | `http://10.0.16.136:30158` |
| `ATM_PORTAL_BASE_URL` | Legacy Backbase Portal upstream | `http://10.0.16.136:8080` |
| `ATM_PROFILER_BASE_URL` | Terminal fleet profiler upstream | `http://10.0.16.136:30558` |
| `ATM_CUSTOMER_BASE_URL` | Customer profile/score upstream | `http://10.0.16.136:30558` |
| `ATM_RAHSAM_BASE_URL` | Rahsam notification worker upstream | `http://10.0.16.136:32300` |
| `ATM_RAHSAM_COMMAND_BASE_URL` | Rahsam command / 100 MB file worker | `http://10.0.16.136:32503` |
| `ATM_UPDATE_BASE_URL` | Software update / screensaver file server | `https://updates.bank.local` |
| `ATM_MONITORING_GRPC_BASE_URL` | Monitoring gRPC backend | `http://192.168.31.59:8000` |
| `ATM_SSL_KEYSTORE_FILE` | Host path to the production PKCS12 keystore (mounted read-only) | `/etc/atm-gateway/tls/keystore.p12` |
| `ATM_SSL_KEY_STORE_PASSWORD` | Keystore password (secret — shell env or `.env` only) | — |

All upstream URLs must be **origin-only** (`scheme://host:port`); path segments belong
to the routes in `route.yml` (Spring Cloud Gateway discards paths in `uri:`).

### Optional (safe defaults in `compose.yaml`)

| Variable | Default here | Notes |
|---|---|---|
| `ATM_HTTPS_PORT` | `8443` | **Host-side** publish port only; the container always listens on 8443 |
| `ATM_SSL_KEY_ALIAS` | `atm-gateway` | Key alias inside the keystore |
| `ATM_SSL_CLIENT_AUTH` | `none` | Switch to `need` (+ trust store) at mTLS PKI rollout |
| `ATM_POOL_MAX_CONNECTIONS` | `4000` | Matches the application default; re-size after load testing |
| `ATM_ARCHIVE_MODE` | `ftps` | Archive relay mode (`ftps`/`ftp`/`minio`) |
| `ATM_ARCHIVE_FTPS_USER` / `ATM_ARCHIVE_FTPS_PASSWORD` | empty | Inject via `.env`; empty pass-through preserves app defaults |

Deliberately **not** listed in `compose.yaml`: `ATM_HEALTH_BASE_URL`,
`ATM_PORTAL_REST_BASE_URL`, `ATM_RAHSAM_LEGACY_BASE_URL`, `ATM_UI_BASE_URL`. These
have fallback chains inside `application.yml`; passing an **empty** value would
override the chain with an empty string and break route resolution. Add them to the
`environment:` block only when they are actually set to non-empty values.

The full verified property↔environment mapping is in
[Configuration](configuration.md).

## JVM memory sizing

`compose.yaml` sets exactly two JVM flags via `JAVA_TOOL_OPTIONS` (the image's
exec-form `ENTRYPOINT` makes the JVM PID 1, which picks up `JAVA_TOOL_OPTIONS`
automatically — verified: the container log starts with
`Picked up JAVA_TOOL_OPTIONS: -XX:MaxRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError`):

```
-XX:MaxRAMPercentage=50.0
-XX:+ExitOnOutOfMemoryError
```

- **`MaxRAMPercentage=50.0`** — the maximum heap is 50 % of the *container* memory
  limit (JVM container awareness / `UseContainerSupport`). With the 2 GiB limit this
  yields `MaxHeapSize = 1073741824` = exactly **1 GiB** (verified with
  `-XX:+PrintFlagsFinal` inside the running container). Percentages scale
  automatically if the container limit changes — re-tuning touches one number.
- **`+ExitOnOutOfMemoryError`** — on `OutOfMemoryError` the JVM exits immediately
  (non-zero status) so the `unless-stopped` restart policy replaces the container
  instead of letting a corrupted-heap process limp on.
- **No fixed `-Xms`/`-Xmx`.** Fixed heaps would have to be maintained in two places
  (flag + container limit) and would not adapt when the limit is re-sized after
  load testing. The percentage approach keeps heap and container limit in lockstep.
  A fixed initial heap (`-Xms`) is a legitimate later optimisation (avoids heap
  growth pauses) only if benchmarking shows it is needed.

### Heap vs. native memory vs. container memory

| Layer | What it is | Who sizes it |
|---|---|---|
| **JVM heap** | Object allocation space (garbage-collected) | `MaxRAMPercentage` × container limit |
| **Native memory** | Everything the JVM process uses *outside* the heap: metaspace (class metadata), code cache (JIT), thread stacks (1 MB default × thread count), GC bookkeeping, **direct/Netty byte buffers**, JNI, compressed-class space, glibc/musl allocator arenas | Not directly settable; bounded by the container limit |
| **Container memory limit** | Hard cgroup ceiling for the *whole process* (heap + native + page cache charged to the cgroup) | `deploy.resources.limits.memory` |

Consequences:

- If heap + native grows past the container limit, the kernel cgroup OOM-kills the
  process (**exit 137**, `OOMKilled: true` in `docker inspect`) — the JVM's own
  `OutOfMemoryError` handling never runs. `-XX:+ExitOnOutOfMemoryError` only covers
  *heap* OOMs, which is why both the heap percentage and the container limit must be
  sized together.
- Netty (Spring Cloud Gateway's server and client) uses **direct buffers** for I/O —
  part of native memory, not heap. How much direct memory a pool consumes depends on
  the connection count, the protocol in use (HTTP/1.1 framing vs HTTP/2 streams),
  buffer configuration, and the traffic pattern — there is no fixed per-connection
  figure to plan from; measure it (§ Benchmarking: record native memory and
  container RSS alongside heap-used). This is the main reason the heap must stay well
  below the container limit (50 %, not 90 %).
- Page cache from file I/O (logs, keystore) is charged to the cgroup but evictable;
  it rarely causes OOM-kill by itself.

## Container memory sizing

**Provisional (current, unvalidated):** limit **2 GiB**, reservation **1 GiB**.

Rationale for the split:

- **Limit (2 GiB)** = hard ceiling. Heap 1 GiB (50 %) + ~1 GiB headroom for metaspace,
  code cache, threads, direct buffers (per-connection cost depends on protocol,
  buffer configuration and workload — there is no fixed per-connection figure to
  budget against; § Outbound connection pools), GC structures and
  allocator overhead. Measured idle/low-load RSS in this reference deployment:
  **~218 MiB** (`docker stats`, 10.7 % of the limit) — consistent with the ~240–255 MiB
  bare-image figure in the README; the headroom exists for *peak* load, not steady state.
- **Reservation (1 GiB)** = soft scheduling hint (`--memory-reservation`): the kernel
  reclaims memory down to this level first under host pressure but never proactively
  kills the container for exceeding it. It tells the host "this service normally wants
  ~1 GiB resident", which helps co-tenanting decisions. It is **not** a limit.

> The 2 GiB limit is a **provisional starting point requiring load testing**. It is
> not claimed to be sufficient — or excessive — for any specific production traffic
> profile. Measure first (§ Benchmarking), then set the limit so that
> *observed peak RSS* (heap peak + native + margin) fits with headroom, and set the
> reservation near the *observed steady-state RSS*.

## Memory sizing scenarios (2, 4, 8 GiB)

`MaxRAMPercentage=50.0` scales the heap automatically with the container limit, so
re-sizing memory is a one-knob change (`deploy.resources.limits.memory` in
`compose.yaml`). The table below is **configuration arithmetic — not measured
capacity**: it shows what each limit *allocates*, not what traffic each limit can
*carry*. Validated numbers come only from § Benchmarking.

| Container limit | Max heap (50 %) | Headroom for non-heap/native |
|---|---|---|
| **2 GiB** (current provisional) | 1 GiB | ~1 GiB |
| **4 GiB** | 2 GiB | ~2 GiB |
| **8 GiB** | 4 GiB | ~4 GiB |

The headroom column must cover, simultaneously (see
[§ Heap vs. native memory](#heap-vs-native-memory-vs-container-memory)):

- Metaspace + JIT code cache (AOT-processed app; class metadata is modest but not zero).
- Thread stacks (~1 MB each × Netty event-loop and worker threads).
- GC bookkeeping and allocator arenas.
- **Netty direct buffers** — bounded by the container limit, *not* by
  `MaxRAMPercentage`; they scale with concurrent connections and streams
  (§ Outbound connection pools), not with the heap percentage.
- Page cache from file I/O (evictable; rarely the OOM cause by itself).

How to read the table:

- **Heap and headroom grow 1:1 with the limit.** A 4 GiB limit doubles both the heap
  and the native headroom versus 2 GiB. The 50 % split is deliberately conservative
  because direct/native memory is the part `MaxRAMPercentage` cannot see.
- **Raising the limit does not reduce per-connection cost.** Each outbound connection
  and each streamed buffer costs the same native memory at 8 GiB as at 2 GiB; a higher
  limit only buys more room before the cgroup OOM-kill (exit 137).
- **Move up a row only on measured evidence** — sustained RSS > 80 % of the limit,
  any `OOMKilled: true` event, or GC pressure while native headroom stays comfortable
  (§ Adjusting resources). When re-sizing, re-check the FD and native budgets that
  depend on connection counts (§ CPU and file-descriptor configuration,
  § Outbound connection pools) — pool capacity is a separate knob.
- **Follow the reservation** to the new *observed steady-state RSS*
  (§ Container memory sizing) after any limit change.

## CPU and file-descriptor configuration

- **CPU limit: 2 CPUs** (`deploy.resources.limits.cpus: "2"` → `--cpus=2`). A hard
  ceiling protects co-tenants; the JVM sees 2 available processors for its GC and
  Netty event-loop sizing. Start conservative; re-evaluate after load testing —
  gateway throughput is often I/O-bound, and TLS handshakes + JSON profile inspection
  are the CPU hot spots to watch.
- **File descriptors: 65536 soft/hard** (`ulimits.nofile`). Budget: the fixed outbound
  pools — up to 4000 connections **per distinct upstream origin** (§ Outbound
  connection pools) — plus concurrent inbound terminal connections, ephemeral ports,
  and keystore/log/SBOM handles. The theoretical worst case with the shipped-default
  origin count is ~36 000 outbound FDs (only if every pool saturates simultaneously —
  the upstreams would fail long before). That ceiling consumes ~55 % of the 65536
  limit, leaving ~29 500 FDs for everything else — arithmetic, not a validated
  headroom claim. Plan from the *observed* peak FD count using the documented policy
  `nofile ≥ observed peak + ≥ 25 % margin` (a **planning policy**, not a library or
  kernel requirement — § Adjusting resources step 6), and recompute whenever
  `ATM_POOL_MAX_CONNECTIONS` or the number of distinct origins changes. Verified
  inside the container (`ulimit -n` → 65536). If `dmesg`/logs ever show
  `Too many open files`, raise both values together.

## TLS secret provisioning

The image ships a **self-signed test keystore** (inside the jar, password `changeit`)
that must never be used in production. `compose.yaml` therefore:

1. Requires `ATM_SSL_KEYSTORE_FILE` (host path) and mounts it **read-only** at
   `/run/secrets/tls/keystore.p12` — a single-file `:ro` bind mount; the container
   root filesystem stays writable exactly as in the image (no read-only-rootfs change).
2. Points the application at it: `ATM_SSL_KEY_STORE=file:/run/secrets/tls/keystore.p12`.
3. Requires `ATM_SSL_KEY_STORE_PASSWORD` with **no default** — the password lives in
   the shell environment or a git-ignored `.env` file, never in `compose.yaml`.

Provisioning checklist:

```bash
# On the Docker host (example: bank-issued PKCS12 keystore)
install -m 600 -o root -g root /secure/path/atm-gateway.p12 /etc/atm-gateway/tls/keystore.p12

# .env next to compose.yaml (git-ignored)
ATM_SSL_KEYSTORE_FILE=/etc/atm-gateway/tls/keystore.p12
ATM_SSL_KEY_STORE_PASSWORD='<from secret manager>'
```

Notes:

- The keystore file **must exist before `docker compose up`** — Docker would otherwise
  create a *directory* at the mount point and TLS startup would fail with a
  keystore-load error.
- TLS behaviour is unchanged by this reference: TLS 1.2 + TLS 1.3, HTTP/2, the
  existing cipher suite, and `ATM_SSL_CLIENT_AUTH=none` until the per-terminal mTLS
  PKI rollout (then set `need` and add the trust-store variables — see
  [Security](security.md)).
- Keystore rotation: replace the host file and `docker compose restart atm-gateway`
  (or `up -d` — the container is recreated). No image rebuild involved.
- With a production keystore signed by a trusted CA, the `--no-check-certificate`
  flag in the image health check could eventually be dropped (tracked in README →
  Container health check); it is harmless with a CA-signed cert either way.

## Upstream configuration

All upstream service addresses are **externalized** as required environment variables
(§ Required) — `compose.yaml` embeds no host addresses, and the development defaults
in `application.yml` (`10.0.16.136:*`) can never leak into a production deployment
because a missing variable fails the deployment instead.

Rules that stay enforced by the application (unchanged here):

- Origin-only URLs (`scheme://host:port`); paths live in `route.yml`.
- **Zero retry filters** on financial/fee/NAJI routes — the gateway must never replay
  a 2200 debit.
- Route timeouts (3 s connect / up to 55 s response) stay strictly below the .NET
  terminal CTS timeouts.
- The upstreams are reached over the `atm-net` bridge network; they are external hosts,
  not Compose services, so no service discovery or extra infrastructure is introduced.
  If the Docker host has restricted egress, ensure the bridge network can reach every
  upstream origin (test with a temporary container on the same network, or check host
  firewall rules for the bridge subnet).

How these origins translate into connection pools — per-host limits, capacity
arithmetic, saturation behaviour, and the sizing procedure — is covered in
[§ Outbound connection pools](#outbound-connection-pools-capacity-and-limits).

## Outbound connection pools: capacity and limits

How Spring Cloud Gateway 5.1.0 + Reactor Netty 1.4.0 (the versions shipped in
`atm-gateway:25`) actually allocate outbound connections. All semantics below were
verified against the deployed jars' bytecode, not recalled from documentation.

### One provider, one pool per remote host

- `HttpClientFactory` builds a **single** `ConnectionProvider` and a **single**
  `HttpClient` shared by every route. Routes pointing at the same `scheme://host:port`
  share one pool; routes with different origins each get their own.
- Pools are keyed by remote address (`PooledConnectionProvider.channelPools`,
  `maxConnectionsPerHost()`): `spring.cloud.gateway.server.webflux.httpclient.pool.max-connections: 4000`
  is therefore **per host:port, not global**.
- Reactor Netty supports per-host overrides (`ConnectionProvider.Builder.forRemoteHost`),
  but Spring Cloud Gateway does not expose them — every pool gets the same 4000.
- The library's own default in Reactor Netty **1.4.0**
  (`max(8, availableProcessors) × 2` = **16** at the 2-CPU limit; verified in the
  `ConnectionProvider.DEFAULT_POOL_MAX_CONNECTIONS` static initializer) is overridden
  by the application's explicit `max-connections: 4000`. If the pool block were ever
  removed from `application.yml`, per-host capacity would silently collapse to 16.
  This and the other library defaults quoted below are **version-specific to
  1.4.0** — re-verify against the shipped jars if the stack changes.

### Capacity arithmetic (configuration math, not measured capacity)

```text
Theoretical aggregate outbound connection ceiling
    = ATM_POOL_MAX_CONNECTIONS (4000) × number of distinct upstream host:port origins
```

Counting origins with the shipped `application.yml` development defaults (example
only — production sets real addresses via the § Required environment variables):

| Upstream variable | Default origin | Notes |
|---|---|---|
| `sip-base-url` | `10.0.16.136:30158` | SIP ISO 8583 + NAJI + Paya routes |
| `portal-base-url` | `10.0.16.136:8080` | Legacy Portal routes |
| `health-base-url` | `10.0.16.136:30558` | Fallback chain via `ATM_PORTAL_REST_BASE_URL` |
| `profiler-base-url` | `10.0.16.136:30558` | Shares the pool with health/customer |
| `customer-base-url` | `10.0.16.136:30558` | Shares the pool with health/profiler |
| `rahsam-worker-base-url` | `10.0.16.136:32300` | |
| `rahsam-command-base-url` | `10.0.16.136:32503` | |
| `rahsam-legacy-base-url` | `10.0.16.136:32306` | Optional in `compose.yaml` |
| `update-base-url` | `updates.bank.local:443` | |
| `monitoring-grpc-base-url` | `192.168.31.59:8000` | Development LAN address |
| `ui-base-url` | `127.0.0.1:1` | Placeholder — set `ATM_UI_BASE_URL` if UI routes are used |

11 variables → **9 distinct origins** with the shipped defaults → theoretical ceiling
9 × 4000 = 36 000 connections. In production, count the distinct `host:port` pairs of
your actual environment values; variables resolving to the same origin share one pool
and one 4000 budget.

> These are **arithmetic ceilings, not capacity claims**. The constraint that bites
> first is usually the upstream server's own connection limit, or FD/native memory
> (§ below) — not the pool number.

### Saturation behaviour: unbounded pending queue + 5 s timeout

- Spring Cloud Gateway builds its fixed pool with `pendingAcquireMaxCount(-1)` —
  an **unbounded** pending-acquire queue (verified in the `HttpClientFactory` FIXED
  branch; Reactor Netty maps a negative cap to `Integer.MAX_VALUE` in
  `AbstractPool.getMaxPendingAcquireSize()`). Left unspecified, Reactor Netty
  **1.4.0** would default the queue to 2 × max-connections (8000 per host) —
  a version-specific default.
- Consequence: when a host's 4000 connections are busy, further requests **queue
  rather than fail immediately**, for up to `acquire-timeout` — **5000 ms** in this
  application (Spring Cloud Gateway maps `pool.acquire-timeout` to Reactor Netty's
  pending-acquire timeout; the 1.4.0 library default is 45 000 ms). After 5 s the
  request fails with a pool-acquire timeout error and is **not replayed**
  (zero-retry rule).
- **The timeout bounds how long a request waits, not how long the queue grows.**
  Under sustained overload (e.g. an upstream stops accepting connections) requests
  keep arriving and each waits up to 5 s; with no queue cap the backlog can
  accumulate while the 5 s window drains it. Queued requests still hold their
  resources (request objects, buffers, the inbound connection), so a growing queue
  costs memory and raises tail latency for every route in the process. And growing
  the pool does not fix an upstream that is itself saturated — it only moves where
  requests wait.
- **Latency approaching 5 s is not proof of pool saturation.** Route latency also
  includes upstream processing and network time, so a slow upstream produces the
  same signal. Diagnose with the pool metrics instead (§ Pool metrics):
  - `reactor.netty.connection.provider.pending.connections` — requests waiting for
    a connection. Non-zero and growing while `...active.connections` sits at
    `...max.connections` indicates the pool is the bottleneck.
  - `...idle.connections` / `...total.connections` — headroom check; a high pending
    count with idle headroom would point elsewhere.
  - Pool-acquire timeout errors in the logs **without** queue growth point at the
    upstream, not the pool; correlate with per-route p95/p99 (§ Benchmarking
    workload 2).

### HTTP/2: which origins can actually use it

`server.http2.enabled: true` in `application.yml` does two things. On the **server**
side it enables HTTP/2 on the inbound TLS listener. On the **client** side, Spring
Cloud Gateway's `HttpClientFactory` reads the same property and, when it is true,
applies `client.protocol(HttpProtocol.HTTP11, HttpProtocol.H2)` to the outbound
`HttpClient` (verified in bytecode). Which protocol an outbound connection actually
uses is then decided per URI scheme (Reactor Netty's `MonoHttpConnect`):

- **TLS origins (`https://...`)** — the connection offers ALPN protocols
  `[h2, http/1.1]` and the upstream server decides. If it selects h2, that
  connection carries **many concurrent streams** instead of one request at a time.
  Runtime negotiation was **not observed** in this reference (no test upstream with
  known ALPN behaviour) — treat the negotiated protocol as a property of the
  upstream server, not of gateway configuration.
- **Cleartext origins (`http://...`)** — HTTP/2 is **not** used. Spring Cloud
  Gateway does not configure `H2C` (cleartext HTTP/2), and Reactor Netty removes
  the `H2` protocol for non-TLS connections, falling back to HTTP/1.1. Most
  configured upstreams (SIP, Portal, Profiler, customer, Rahsam, monitoring gRPC)
  are cleartext with the shipped defaults.

When an origin does negotiate h2:

- The 4000-per-host cap counts h2 **connections**, while effective request
  concurrency can be far higher. Reactor Netty routes these connections through
  its `Http2ConnectionProvider`, which copies `maxConnections()` from the shared
  pool spec and applies the same unbounded pending-acquire convention (−1).
- The per-connection stream ceiling is the upstream's
  `SETTINGS_MAX_CONCURRENT_STREAMS` — not controllable from gateway configuration.
- HTTP/1.1-only upstreams keep the one-connection-per-in-flight-request model.

### File-descriptor and native-memory budget

- Every pooled connection holds one FD. Worst case:
  `4000 × distinct origins + inbound terminal connections + overhead`.
- With the shipped-default example (9 origins): ~36 000 outbound FDs worst case —
  that consumes ~55 % of the 65536 `nofile` limit and leaves ~29 500 FDs for
  inbound terminal connections, ephemeral ports, and keystore/log handles. This is
  **arithmetic ceiling, not validated headroom**. **Recompute `nofile` whenever
  `ATM_POOL_MAX_CONNECTIONS` or the origin count changes** (§ CPU and
  file-descriptor configuration).
- Each connection also costs direct-buffer/native memory (§ Heap vs. native memory)
  whose size depends on the protocol, buffer configuration, and workload — there is
  no fixed per-connection figure. Pool growth is a native-memory decision as much as
  an FD one: measure RSS/native growth against connection count during the soak
  (§ Benchmarking workload 7).

### Pool metrics (off by default)

`pool.metrics` defaults to `false`, so no pool gauges are exported. Setting
`spring.cloud.gateway.server.webflux.httpclient.pool.metrics: true` (an application
configuration change — decide after measuring, not part of this reference) switches
on Reactor Netty's Micrometer pool metrics. The 1.4.0 registrar exports **six
gauges per pool**, tagged by pool name and remote address
(`reactor.netty.connection.provider.*`): `total.connections`,
`active.connections`, `idle.connections`, `max.connections`,
`max.pending.connections`, and `pending.connections`. These are the measurements
the capacity procedure below needs to size `ATM_POOL_MAX_CONNECTIONS` from
observed usage. (The meter enum also defines `pending.connections.time` and
`connections.lifetime` timers, but the Micrometer registrar does not register
them.)

### Capacity tuning procedure

Configuration math sets the ceiling; observed usage sets the required value. Run
against the § Benchmarking workloads, one knob at a time:

1. **Measure per-origin usage** — enable `pool.metrics: true` in the load-test
   environment; record the six per-pool gauges (§ Pool metrics) — total/active/idle/
   max/max-pending/pending connections — during workload 2 (concurrent upstream
   requests) and workload 6 (sustained throughput).
2. **Size the pool** — set `ATM_POOL_MAX_CONNECTIONS` ≥ observed peak concurrent
   connections *per origin* × safety factor (start at 1.5–2×). The value applies to
   every origin equally (no per-host overrides via Spring Cloud Gateway).
3. **Recompute FDs** — from *observed* peak FD count, not the theoretical ceiling:
   `nofile` ≥ observed peak + ≥ 25 % planning margin (§ Adjusting resources, step
   6). If observed outbound FD usage approaches half the limit, raise `nofile`
   before it binds.
4. **Re-check native memory** — each connection *may* add direct-buffer/native
   memory, but there is no fixed per-connection figure (§ Outbound connection
   pools); confirm RSS headroom at the chosen container limit (§ Memory sizing
   scenarios) against *observed* growth and re-run the soak (workload 7).
5. **Watch the saturation signal** — latency approaching the 5 s `acquire-timeout`
   alone is **not** proof of pool saturation (a slow upstream looks the same).
   Confirm with the pool gauges (§ Saturation behaviour): `pending.connections`
   growing while `active.connections` sits at `max.connections` means the pool is
   the bottleneck — raise it if FD/native headroom exists, or treat the upstream's
   own connection limit as the real constraint.

## Graceful shutdown

The shutdown chain, end to end (all verified live):

1. `docker compose stop` (or `down`, or an orchestrator drain) sends **SIGTERM**.
2. The image's exec-form `ENTRYPOINT` makes the **JVM PID 1**, so SIGTERM reaches the
   JVM directly (no shell wrapper to swallow it). `stop_signal: SIGTERM` in
   `compose.yaml` states this explicitly.
3. The JVM shutdown hook triggers Spring Boot graceful shutdown
   (`server.shutdown: graceful`): *"Commencing graceful shutdown. Waiting for active
   requests to complete"* — in-flight requests drain up to
   `spring.lifecycle.timeout-per-shutdown-phase: 65s` (sized for 2200 cash withdrawals:
   55 s upstream cap + margin).
4. `stop_grace_period: 75s` gives Docker a 75 s window before SIGKILL: 65 s Spring
   drain + 10 s margin for JVM shutdown hooks (metrics flush, connection close,
   `ExitOnOutOfMemoryError`-adjacent cleanup). SIGKILL at 65 s would truncate the
   drain the application was explicitly configured for.
5. The process exits **143** (128 + SIGTERM) with
   *"Graceful shutdown complete"* in the logs; `OOMKilled: false`.

Observed in validation: idle container stopped in ~2.2 s (drain completes as soon as
no requests are active); exit code 143; both shutdown log lines present.

Restart policy `unless-stopped`: the container is restarted after crashes and Docker
daemon restarts, but stays down after an explicit `docker compose stop` — operators
are not fighting an auto-restart during maintenance windows.

## Health checks

The runtime image **already declares** a Docker `HEALTHCHECK` (added in the image
optimisation work) and the Corretto Alpine base ships **busybox `wget`** — verified
in the actual image: `/usr/bin/wget` (BusyBox 1.37), `nc` available, **no `curl`**.
No packages were added and no fragile probe was invented.

The image's probe:

```
wget -q --no-check-certificate --spider -T 4 https://localhost:8443/actuator/health
```

- `--spider` checks status without downloading the body; `-T 4` bounds the probe.
- `--no-check-certificate` is required because the default keystore is self-signed
  (verified earlier: the probe still fails on connection errors and non-2xx).
- Timing: `--interval=30s --timeout=5s --start-period=20s --retries=3` — the start
  period covers the measured ~3.3 s AOT startup plus JVM warm-up.

**`compose.yaml` intentionally does not override it.** Compose inherits image health
checks automatically, so `docker compose ps` / `docker inspect` report
`healthy`/`unhealthy` from a single source of truth (the image), with no drift
between two definitions. Verified live with this reference: container reached
`healthy` (failing streak 0) and `docker compose ps` showed the health column; the
health endpoint itself returned
`{"groups":["liveness","readiness"],"status":"UP"}`.

**Actuator is not published.** Only port 8443 (the application port) is exposed;
`/actuator/health` and `/actuator/metrics` are reachable *inside* the container
network only (probe + optional reverse-proxy scrape). No additional port mappings
were added for Actuator.

If an external orchestrator (Kubernetes, Swarm, Nomad) later consumes this service,
the same endpoint maps directly to liveness/readiness probes
(`management.endpoint.health.probes.enabled: true` is already on in the application).

## Streaming, large transfers, and heap

The application keeps large transfers **streamed** end to end, and this is why the
8 MB in-memory codec cap and the 100–250 MB route limits do **not** translate into
equivalent heap requirements:

- `spring.http.codecs.max-in-memory-size: 8MB` bounds only the buffers that are
  *fully materialised in heap* (e.g. JSON profile inspection in filters, 4–8 MB
  Profiler payloads). It is a per-message cap, not a per-connection allocation:
  concurrent inspected messages × 8 MB is the worst-case heap contribution, and the
  50 %-of-container heap (1 GiB) already absorbs hundreds of concurrent 8 MB
  buffers before pressure matters.
- Routes carrying 100 MB / 250 MB payloads (e.g. Rahsam file worker, update
  archives) stay **purely streamed**: WebFlux/Reactor Netty moves data through small
  fixed-size buffers (direct/native memory, not heap) from socket to upstream without
  ever assembling the body in memory. Memory use is **O(concurrency × buffer size)**,
  not O(file size) — a 250 MB download costs roughly the same heap as a 1 KB request.
- Therefore raising upload/download limits does **not** automatically require
  equivalent heap allocations *while streaming is working correctly*. The heap risk
  appears only when a large body is accidentally routed through an in-memory
  aggregation point (a filter that reads the whole body, a codec limit raised to
  match the file size, or a non-streaming client). If load testing shows heap
  growth proportional to transfer size, suspect an accidental materialisation —
  fix the route/filter, do not grow the heap.
- What large transfers *do* consume is **native/direct memory and file descriptors**
  (concurrent streams × buffers × connections) — covered by the container-limit
  headroom and the 65536 `nofile` budget, and the first things to watch in
  [§ Benchmarking](#benchmarking-plan).

## Monitoring recommendations

What already exists (no changes needed):

- **Actuator** (in-container only): `/actuator/health` (with liveness/readiness
  probe groups), `/actuator/metrics`, `/actuator/prometheus` — all exposed by the
  application config. Scrape options, in order of preference:
  1. Attach a metrics collector (Prometheus + node-exporter-style sidecar, or the
     bank's collector) to the `atm-net` network and scrape
     `https://atm-gateway:8443/actuator/prometheus` from inside the network — keeps
     Actuator unpublished to the host.
  2. If scraping from the host is unavoidable, publish the port on a
     localhost/admin-only interface (`127.0.0.1:PORT:8443` style) behind the
     existing reverse proxy — never on a public interface.
- **Docker-native**: `docker stats atm-gateway` (CPU, mem usage vs 2 GiB limit),
  `docker compose ps` (health column), `docker inspect atm-gateway`
  (`.State.Health`, `.State.OOMKilled`, `.State.ExitCode`, restart count).
- **Logs**: startup line `Picked up JAVA_TOOL_OPTIONS: ...` proves the JVM flags
  took effect; `Started AtmGatewayApplication in ~3.3 s` marks readiness; the
  `GracefulShutdown` pair marks clean drains.
- **OOM forensics**: with `+ExitOnOutOfMemoryError`, a heap OOM exits the process and
  the restart policy recovers it; `docker inspect .State.OOMKilled` distinguishes a
  cgroup kill (137, `OOMKilled: true` — native memory exceeded the limit) from a heap
  OOM (JVM exit, `OOMKilled: false`).
- **SBOM/vulnerability scanning** for the image: README → SBOM and vulnerability
  scanning (CycloneDX at `/app/sbom.cdx.xml`).

Optional JVM-side additions (via `JAVA_TOOL_OPTIONS`, no application change):

- GC visibility: `-Xlog:gc*:file=/tmp/gc.log:time,uptime,level,tags:filecount=3,filesize=20m`
  (`/tmp` is writable in the image; rotate or ship out).
- Heap-dump on OOM: `-XX:+HeapDumpOnOutOfMemoryError -XX:HeapDumpPath=/tmp` — note
  dumps of a 1 GiB heap are large and contain sensitive data; enable only with a
  plan for secure collection and deletion.

Alerting thresholds to start with (adjust after benchmarking): container memory > 80 %
of limit sustained; `docker inspect` health = `unhealthy`; any `OOMKilled: true` event;
restart count > 0; GC pause p99 above the SLO agreed with the terminal side (route
timeouts give the outer bound: 55 s).

## Benchmarking plan

**No benchmark results are claimed anywhere in this document.** The 2 GiB / 1 GiB /
50 % / 2 CPU values are provisional; this plan is how they become validated.

Environment: a dedicated load-test host (or VM) matching the production CPU
architecture, the production keystore, reachable upstream stubs or a staging bank
network, and the exact `atm-gateway:25` image. Run with the same `compose.yaml`
(same limits) — never benchmark without the cgroup limits in place, since the JVM
sizes itself from them.

Workloads (each measured separately, then in combination):

| # | Workload | What it exercises | Key metrics |
|---|---|---|---|
| 1 | Concurrent terminal connections (ramp to expected fleet size, then hold) | Accept path, thread/buffer scaling, TLS sessions | RSS, FD count (`ls /proc/1/fd | wc -l`), accept latency, health |
| 2 | Concurrent upstream requests (steady POST mix across SIP/NAJI/Portal routes at expected RPS) | Outbound pool (4000), route timeouts, backpressure | Pool usage (actuator metrics), latency p50/p95/p99, RSS |
| 3 | TLS connection rate (new connections/sec, session reuse on vs off) | Handshake CPU, session cache | CPU %, handshake latency, RSS |
| 4 | Large file uploads and downloads (100 MB / 250 MB routes + archive relay) | **Streaming correctness**, direct buffers, FDs | Heap flat vs. transfer size (the § Streaming check), RSS, CPU, disk I/O |
| 5 | Profiler JSON requests (4–8 MB bodies, inspected in filters) | 8 MB in-memory codec cap, heap for inspected messages | Peak heap, GC frequency, latency |
| 6 | Sustained throughput (30–60 min at expected peak RPS × safety factor) | Everything together, steady state | All of the above + leak indicators (RSS slope) |
| 7 | Peak/soak for memory sizing | Peak heap, native, container RSS | `MaxHeapSize` used vs. committed; cgroup `memory.peak`, `memory.max` events |

Measurement tooling:

- **Load generation**: k6, Gatling, or wrk2 with TLS support; scripts per workload
  above. Drive from a second host so the generator is not the bottleneck.
- **JVM internals**: JFR (`-XX:StartFlightRecording` via `JAVA_TOOL_OPTIONS`) for
  allocation/GC/thread profiles; `-Xlog:gc*` for **GC pause duration** (p50/p99/max);
  actuator `/actuator/prometheus` for heap-used, pool metrics (pool gauges require
  `spring.cloud.gateway.server.webflux.httpclient.pool.metrics: true` in the test
  environment — § Outbound connection pools), request latency.
- **Container/host**: `docker stats` sampled per second (or cgroup files:
  `memory.current`, `memory.peak`, `cpu.stat`, `memory.events` for **OOM events**);
  record **native memory and container RSS** alongside heap-used to compute the
  native/heap split.
- **OOM events**: watch `docker inspect .State.OOMKilled` and cgroup `memory.events`
  (`oom`, `oom_kill` counters) during every run; any occurrence invalidates the
  current limits.

Pass criteria to define *before* the runs (suggested): zero OOM-kill events in the
soak; p99 latency within the terminal-side timeout budget (route caps: 55 s
withdrawals, 35 s NAJI); GC pause p99 small relative to route timeouts; heap peak
≤ 70 % of `MaxHeapSize`; container RSS peak ≤ 80 % of the limit; no FD exhaustion;
graceful shutdown clean under load (drain completes, exit 143).

## Adjusting resources after load testing

Decision procedure (one knob-pair at a time, re-running the relevant workload):

1. **Container memory limit** — set from *observed peak RSS* (workloads 1–7 combined)
   with ≥ 20 % headroom: `limit ≈ peak RSS × 1.25`, rounded up. If native/direct
   memory dominates (RSS ≫ heap-used), the limit must grow even when the heap is
   comfortable — do not "fix" native pressure by shrinking the heap.
2. **Heap percentage** — keep `MaxRAMPercentage` such that
   `peak heap-used ≤ 70 % of MaxHeapSize` and `MaxHeapSize + observed native ≤ 80 %
   of limit`. With a 2 GiB limit, 50 % (1 GiB heap) is the default; move to 40–60 %
   only on measured evidence. If GC pause p99 is the binding constraint and native
   headroom exists, raise the percentage; if OOM-kills (137) occur, lower it and/or
   raise the limit.
3. **Memory reservation** — set near *observed steady-state RSS* (workload 6), so
   host pressure reclaims soft first.
4. **CPU limit** — from sustained CPU % during workload 6: keep peak ≤ 70–80 % of the
   limit. TLS-handshake-heavy profiles (workload 3) are usually the driver.
5. **`ATM_POOL_MAX_CONNECTIONS`** — from observed concurrent upstream connections
   *per origin* (actuator pool metrics during workload 2; requires
   `pool.metrics: true` in the test environment — § Outbound connection pools). The
   value applies **per distinct upstream origin**, so raising it raises the aggregate
   ceiling by `(new value − 4000) × origin count`: re-check `nofile` (§ CPU and
   file-descriptor configuration) and native/RSS headroom after. Saturation shows up
   as `pending.connections` growth and pool-acquire-timeout errors — latency alone
   is not evidence (§ Outbound connection pools → Saturation behaviour).
6. **`nofile`** — recompute from *observed* peak FD count (workloads 1, 2, 4) using
   the planning policy `nofile ≥ observed peak + ≥ 25 % margin`. This is a documented
   planning policy chosen for this reference, not a requirement of Reactor Netty,
   Spring, or the kernel; tighten or loosen it only with measured evidence.
7. **Stop grace period** — keep 75 s unless the measured drain under load exceeds it
   (it should not: 65 s is the application cap).

After any change: `docker compose config` (diff the resolved values) → re-run the
affected workload → update this document's numbers from *measured* values, marking
them benchmark-validated with date, workload mix, and tooling versions. Until then,
every number remains **provisional**.

## Assumptions and limitations

- **Single instance**: `container_name: atm-gateway` pins one replica (required for
  the documented `docker stats atm-gateway` workflow). Horizontal scale-out is out of
  scope for this reference — use an orchestrator that manages replicas/health per
  instance; the image and application already support it.
- **Upstreams are external hosts** reachable from the Docker host's network; the
  Compose file neither proxies nor discovers them.
- **No persistence requirement**: the gateway is stateless (AOT-processed, no
  database/Redis/MongoDB introduced); `/tmp` usage (GC logs, heap dumps) is ephemeral
  by design.
- **Compose v2 required** (`docker compose`, validated with 5.8.1): `deploy.resources`
  limits/reservations and `ulimits` are honored by the Compose v2 engine without
  Swarm. Legacy `docker-compose` v1 does not honor `deploy.resources`.
- **Host kernel defaults**: memory/CPU limits use the default cgroup v2 (or v1)
  driver settings of the installed Docker engine; no special kernel configuration
  (including ZRAM) is assumed or required.
- **Pool semantics verified from the deployed jars**: the per-host pooling,
  unbounded-pending-queue + 5 s timeout, the cleartext-vs-TLS HTTP/2 protocol
  selection, and the 4000-per-origin behaviour described in § Outbound connection
  pools were read from the actual
  `spring-cloud-gateway-server-webflux-5.1.0` / `reactor-netty-*-1.4.0` bytecode in
  `atm-gateway:25` (not from documentation recall); the capacity numbers themselves
  remain unvalidated pending § Benchmarking. Actual ALPN negotiation with real
  upstreams was not observed (no test upstream) — see § HTTP/2.
- **Validation performed for this reference** (all on the committed image, this
  host): `docker compose config` resolution; fail-fast on missing required
  variables; container start → `healthy` via the inherited image health check;
  `Picked up JAVA_TOOL_OPTIONS` with both flags; `MaxHeapSize = 1 GiB` = 50 % of the
  2 GiB limit; `ulimit -n` = 65536 soft/hard; health endpoint UP via the published
  port; `docker stats` 218.5 MiB / 2 GiB; SIGTERM → graceful shutdown → exit 143 in
  ~2.2 s; clean `docker compose down`.