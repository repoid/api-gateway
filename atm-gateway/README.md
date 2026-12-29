# atm-gateway

ATM / Kiosk terminal-facing edge gateway for the `api-gateway` platform. It is a Spring Boot
application built on **Spring Cloud Gateway Server WebFlux** that terminates HTTPS/HTTP2
connections from `.NET` ATM and Cashless Kiosk terminals (`WebAtm.exe` /
`WebAtm.Business.Agent.exe`) and routes their requests to internal bank upstream services.

The functional requirements for this gateway are defined by the authoritative
**Java Terminal Proxy & Unified Service Gateway Specification**
(`JAVA-TERMINAL-PROXY-SPECIFICATION.md`, maintained outside this repository). Terminals may
only reach the internal bank services through this gateway; direct terminal egress to SIP,
Rahsam, Profiler, FTPS, or the Internet is blocked at the network level.

> **Status:** this module is currently an application skeleton. It contains no custom Java
> code beyond the Spring Boot entry point; all gateway behaviour comes from Spring Cloud
> Gateway auto-configuration plus externalized route configuration. See
> [Implementation Status](docs/implementation-status.md).

## Position in the platform

The repository is a two-module Maven reactor:

| Module | Role |
|---|---|
| `cor-gateway` | Core gateway engine library: packages the Spring Cloud Gateway WebFlux starter, Actuator, and Prometheus metrics as a reusable plain jar. |
| `atm-gateway` | This module. The ATM-specific Spring Boot application that depends on `cor-gateway` and supplies ATM deployment configuration. |

`atm-gateway` does not modify or extend `cor-gateway`; it consumes it as a library dependency.

## Contents

- Single Java class: [`AtmGatewayApplication`](src/main/java/ir/bmi/atm/gateway/AtmGatewayApplication.java)
  (`@SpringBootApplication`, package `ir.bmi.atm.gateway`).
- Configuration: [`src/main/resources/application.yml`](src/main/resources/application.yml)
  and the `dev` profile file
  [`src/main/resources/application-dev.yml`](src/main/resources/application-dev.yml).
- Test TLS material: [`src/main/resources/keystore.p12`](src/main/resources/keystore.p12)
  (self-signed, development/testing only — see
  [Configuration → HTTPS test keystore](docs/configuration.md#https-test-keystore-developmenttesting-only)).
- Route definitions are loaded through `spring.config.import` from separate route
  configuration files; their contents are outside the scope of this documentation.
- Container images: the root-level [`Dockerfile`](../Dockerfile) (dedicated Amazon Corretto
  Maven build image `api-gateway-build:25`) and [`Dockerfile`](Dockerfile) (ATM runtime
  image), with the matching root-level [`.dockerignore`](../.dockerignore) — see [Docker](#docker).

## Documentation

| Document | Subject |
|---|---|
| [Architecture](docs/architecture.md) | Components, request lifecycle, Spring Cloud Gateway integration |
| [ATM Integration](docs/atm-integration.md) | Terminal-facing interfaces, backend domains, specification mapping |
| [Configuration](docs/configuration.md) | Verified property reference and environment overrides |
| [Security](docs/security.md) | Implemented transport behaviour and outstanding security requirements |
| [Implementation Status](docs/implementation-status.md) | Implemented vs. planned vs. unresolved |
| [Deployment](docs/deployment.md) | Docker Compose deployment reference (resources, memory sizing scenarios, connection-pool capacity, JVM/TLS/upstream config, graceful shutdown, benchmarking plan) |

## Technology stack

| Component | Version |
|---|---|
| Java | 25 |
| Spring Boot | 4.2.0 |
| Spring Cloud | 2026.0.0 |
| Spring Cloud Gateway Server WebFlux | 5.1.0 |
| Reactor Netty | 1.4.0 |
| Netty | 4.2.x |

Versions are managed by the root `pom.xml` (`spring-boot-dependencies` and
`spring-cloud-dependencies` BOM imports).

## Build

The repository does **not** contain a Maven Wrapper (`.mvn/` is empty and there is no `mvnw`
script). Use any Maven 3.9+ installation. From the repository root:

```bash
# Build this module and its reactor dependency (cor-gateway)
mvn -pl atm-gateway -am package

# Skip tests (the module currently has no test sources)
mvn -pl atm-gateway -am package -DskipTests
```

The build produces the executable Spring Boot jar
`atm-gateway/target/atm-gateway-1.0.0.jar` (repackaged by `spring-boot-maven-plugin`).
The jar also contains the AOT-processed application classes (see below) and the committed
test keystore.

## AOT processing

`mvn -pl atm-gateway -am package` runs Spring Boot **Ahead-of-Time (AOT) processing** as
part of the normal build. The `spring-boot-maven-plugin` `process-aot` goal (bound to
`prepare-package`) boots the application context once at build time and pre-generates the
bean definitions and initializer as Java sources under
`atm-gateway/target/spring-aot/main/sources`, compiles them to
`target/spring-aot/main/classes`, and writes generated resources to
`target/spring-aot/main/resources`. A `maven-resources-plugin` execution declared after the
Spring Boot plugin copies both outputs into `target/classes`, so they are packaged into
`BOOT-INF/classes` of the jar (`AtmGatewayApplication__BeanDefinitions`,
`AtmGatewayApplication__BeanFactoryRegistrations`,
`AtmGatewayApplication__ApplicationContextInitializer`, plus generated `__BeanDefinitions`
classes for Spring Boot / Spring Cloud / Actuator auto-configurations).

AOT mode is selected **at runtime**, not at build time:

```bash
# Regular JVM mode (default) — reflection-based context startup, unchanged behaviour
java -jar atm-gateway/target/atm-gateway-1.0.0.jar

# AOT mode — uses the pre-generated bean definitions
java -Dspring.aot.enabled=true -jar atm-gateway/target/atm-gateway-1.0.0.jar
# or: SPRING_AOT_ENABLED=true java -jar atm-gateway/target/atm-gateway-1.0.0.jar
```

`org.springframework.aot.AotDetector` reads the `spring.aot.enabled` flag (system property
or `SPRING_AOT_ENABLED` environment variable); when it is set, Spring Boot loads the
generated `__ApplicationContextInitializer` instead of scanning conditions at startup.
Normal development execution (`mvn spring-boot:run`, plain `java -jar`) is unaffected.

**JVM AOT processing is not GraalVM native-image compilation.** AOT processing here only
pre-computes Spring's bean definitions as ordinary JVM bytecode; the application still runs
on a full JVM (Corretto 25 in the Docker image) with normal JIT, class loading, and
reflection available. GraalVM `native-image` compilation (producing a standalone binary,
which is what the generated `META-INF/native-image` reachability metadata primarily serves)
is **not** used or required by this module.

Verified with Spring Boot 4.2.0 / Spring Cloud 2026.0.0 / Spring Cloud Gateway 5.1.0: the
AOT engine processes the full context including Spring Cloud Gateway auto-configurations,
and the jar starts in both regular and AOT mode (health endpoint UP, routes registered).

## Run

```bash
# Default profile (HTTPS on 8443 with the committed test keystore)
java -jar atm-gateway/target/atm-gateway-1.0.0.jar

# dev profile (plain HTTP on port 8080 by default)
java -jar atm-gateway/target/atm-gateway-1.0.0.jar --spring.profiles.active=dev
```

Verify with `curl -k https://localhost:8443/actuator/health` (`-k` is required because the
committed test certificate is self-signed). See [Configuration](docs/configuration.md) for
the full environment-variable reference.

## Docker

The Docker architecture uses **two images**, both based on `amazoncorretto:25-alpine`
**pinned by digest** (`sha256:1124f698f69d…afd20b21a9dc` — the same digest in both
Dockerfiles) so the build-time and runtime JVM are not merely the same distribution and
major version but byte-identical Amazon Corretto 25 Alpine builds:

1. **Build image** — root-level [`Dockerfile`](../Dockerfile), tagged `api-gateway-build:25`.
   It installs Maven 3.9.16 directly from the official Apache distribution (SHA-512 verified,
   no `apk maven` package, which would drag in a second JDK), copies the complete
   multi-module project into `/workspace`, and runs the full reactor build
   (`mvn -B -ntp clean package`) including Spring Boot AOT processing, plus a CycloneDX SBOM
   of the whole dependency tree (`cyclonedx-maven-plugin:makeAggregateBom` → `target/bom.xml`).
   Maven dependencies live in a BuildKit **cache mount** (`--mount=type=cache,target=/root/.m2`),
   not in an image layer, which keeps the builder image ~25 % smaller (784 MB vs 1.05 GB).
   The resulting artifacts (`cor-gateway/target/cor-gateway-1.0.0.jar`,
   `atm-gateway/target/atm-gateway-1.0.0.jar`, `target/bom.xml`) live inside the image.
2. **ATM runtime image** — [`Dockerfile`](Dockerfile), tagged `atm-gateway:25`. It consumes
   the already-built JAR from the build image via `ARG BUILD_IMAGE=api-gateway-build:25`,
   extracts it with Spring Boot's official **tools jarmode** into four separate Docker
   layers, and adds nothing else: no Maven, no sources, no compilation, and no original fat
   JAR. It runs as the non-root user `appuser` (uid/gid 10001), exposes `8443`, and sets
   `SPRING_AOT_ENABLED=true`.

### Image build sequence

The build image must be built **first**; both commands run from the repository root (the
build context is the repository root, and the root [`.dockerignore`](../.dockerignore) keeps
the context small):

```bash
# From the repository root
docker build -f Dockerfile -t api-gateway-build:25 .        # 1. Corretto Maven build image + full reactor build
docker build -f atm-gateway/Dockerfile -t atm-gateway:25 .  # 2. ATM runtime image from the build image
```

To point the runtime image at a differently tagged build image:

```bash
docker build -f atm-gateway/Dockerfile --build-arg BUILD_IMAGE=my-build:25 -t atm-gateway:25 .
```

POMs are copied before sources, so a source-only change reuses the cached dependency layer
(`dependency:go-offline`) and only re-runs compilation/packaging. With a warm Maven cache
mount, a source-only change rebuilds in **~12 s**; a fully cached build completes in **<1 s**.

### Build caching and reproducibility

- The Maven repository is a **BuildKit cache mount**, shared by every normal build on the
  machine and never baked into an image layer. Reproducibility is unaffected: all dependency
  and plugin versions are pinned by the POMs, so a warm cache can only serve the exact same
  artifacts a cold build would download.
- `docker build --no-cache` re-runs every step **and gets an isolated (throwaway) Maven
  cache**, so a `--no-cache` builder build takes as long as a cold build (~8.5 min here,
  dominated by network downloads: the pinned Maven tarball and the full dependency set).
  This is BuildKit behaviour, not a project regression — normal (non-`--no-cache`) builds
  keep sharing the warm cache.
- Cache mounts can be evicted by the Docker daemon's garbage collector under disk pressure
  (observed on a disk-heavy host: the next source-change build then re-downloaded
  dependencies, ~4 min, and re-warmed the cache). Builds remain correct in all cases —
  only the duration changes.
- The base-image digest update procedure is documented at the top of both Dockerfiles
  (`ARG CORRETTO_IMAGE` is the single place to change the base per file; update both in one
  commit).

### Why a dedicated Corretto build image

- **Identical JDK for build and runtime** — both images pin the same Corretto base-image
  digest, so classes are compiled and executed by the exact same Corretto 25 build
  (`25.0.5.1+2-LTS`, vendor Amazon.com Inc.).
- **No foreign base images** — neither Eclipse Temurin nor an official `maven:*` image is
  used; Maven is installed into the Corretto image itself.
- **Reproducibility** — the Maven version is pinned and its download is checksum-verified
  inside the Dockerfile.
- **Runtime hygiene** — the runtime image contains only the extracted application layers;
  it never runs Maven, compiles anything, or ships the original fat JAR.

### Layered image strategy (Spring Boot tools jarmode)

The runtime image follows the official Spring Boot layered-Dockerfile layout
([Spring Boot reference → Container Images → Dockerfiles](https://docs.spring.io/spring-boot/reference/packaging/container-images/dockerfiles.html)).
An intermediate **extraction stage** renames the built executable JAR to `application.jar`
and runs:

```bash
java -Djarmode=tools -jar application.jar extract --layers --destination extracted
```

This produces the four layers declared in the JAR's `BOOT-INF/layers.idx`:

| Layer | Contents | Change frequency |
|---|---|---|
| `dependencies` | 92 third-party jars (`lib/*.jar`) | only on dependency updates |
| `spring-boot-loader` | loader layer (kept for the official four-layer layout) | rare |
| `snapshot-dependencies` | SNAPSHOT jars (empty for releases) | rare |
| `application` | thin `application.jar` (346 KB) + `lib/cor-gateway-1.0.0.jar` | every build |

Each layer is copied with its own `COPY --from=extract` step, so every `COPY` becomes a
separate Docker layer. Docker (and any registry) then reuses the unchanged dependency
layers across image builds and pushes — only the small `application` layer is new after a
code change. The thin `application.jar` references the extracted jars through its manifest
`Class-Path: lib/*.jar`; the `application/lib` and `dependencies/lib` directories merge at
`/app/lib` (93 jars). The container starts the **thin** jar, not the fat JAR:

```dockerfile
ENTRYPOINT ["java", "-jar", "application.jar"]
```

The extracted layout is also AOT-cache/CDS friendly per the Spring Boot documentation; the
existing build-time AOT processing (`SPRING_AOT_ENABLED=true`) is unchanged.

### Container health check

The runtime image declares a Docker-level `HEALTHCHECK` against the application's own
`/actuator/health` endpoint (the only management endpoints exposed are `health` and
`metrics`):

```dockerfile
HEALTHCHECK --interval=30s --timeout=5s --start-period=20s --retries=3 \
    CMD wget -q --no-check-certificate --spider -T 4 https://localhost:8443/actuator/health || exit 1
```

- busybox `wget` ships with the Corretto Alpine base — no extra packages.
- `--no-check-certificate` is required because the container serves the committed
  **self-signed test** certificate (busybox wget verifies TLS by default). Verified: the
  probe still fails on connection errors and non-2xx responses, so it is a real health
  signal, not a no-op. With a production keystore (proper CA) the flag could be dropped.
- `--start-period=20s` covers the measured ~3 s AOT startup plus JVM warm-up; after the
  start period the container reports `healthy`/`unhealthy` via `docker inspect` /
  `docker ps`.

### SBOM and vulnerability scanning

- The builder generates a **CycloneDX 1.6** SBOM of the complete dependency tree
  (104 components) with `org.cyclonedx:cyclonedx-maven-plugin:2.9.1:makeAggregateBom`
  (build-time only; it adds no dependency to any artifact) and the runtime image ships it
  at **`/app/sbom.cdx.xml`**.
- Vulnerability scanning workflow (any machine with registry access to the trivy DB):

  ```bash
  docker run --rm -v /var/run/docker.sock:/var/run/docker.sock \
    aquasec/trivy:latest image atm-gateway:25
  ```

  Note: on networks where `ghcr.io`/`mirror.gcr.io` are blocked the trivy vulnerability DB
  cannot be downloaded; the DB-free scanners still work and were verified clean:

  ```bash
  docker run --rm -v /var/run/docker.sock:/var/run/docker.sock \
    aquasec/trivy:latest image --scanners misconfig,secret --skip-db-update atm-gateway:25
  ```

### JVM and resource configuration

- The JVM runs with **default container-aware ergonomics** — no memory flags are baked in.
  With no container memory limit, `UseContainerSupport` is on and the heap sizes to 25 % of
  host RAM (`MaxRAMPercentage=25.0` default); measured steady-state RSS is ~240–255 MiB.
- With a memory limit the heap adapts automatically (verified: `-m 512m` →
  `MaxHeapSize = 128 MiB` = 25 %). No `JAVA_TOOL_OPTIONS`/`-Xmx` wrapper is needed.
- To tune memory in a deployment, pass standard options at runtime, e.g.
  `docker run -e JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60" ...` (the exec-form
  `ENTRYPOINT` picks them up; the JVM stays PID 1 and graceful shutdown is unaffected).
- CPU: no limits are baked in; set `--cpus`/`--memory` at deploy time as appropriate.

### Why `cor-gateway` has no runtime image

`cor-gateway` is a reusable **library** JAR (packaging `jar`, no Spring Boot application
entry point); it is consumed as a Maven dependency of `atm-gateway` and is placed in the
runtime image's `application` layer (`lib/cor-gateway-1.0.0.jar`) by the reactor. It is not
independently runnable, so it deliberately gets no standalone runtime image. When another
module becomes a runnable Spring Boot application, add a sibling runtime Dockerfile that
extracts its JAR from the same `api-gateway-build:25` image via the same `BUILD_IMAGE`
pattern — no changes to the build image are required.

### Running the ATM container

```bash
docker run -d --name atm-gateway -p 8443:8443 atm-gateway:25
```

The application binds `0.0.0.0` inside the container (Spring Boot default — `server.address`
is not set), so Docker port publishing works without extra configuration. The committed
test keystore is packaged inside the jar, so no volume mounts or secrets are needed for
local testing.

Verify:

```bash
curl -k https://localhost:8443/actuator/health
# {"groups":["liveness","readiness"],"status":"UP"}

docker logs atm-gateway          # inspect startup / request logs
docker logs -f atm-gateway       # follow
docker stop atm-gateway          # SIGTERM → graceful shutdown (server.shutdown: graceful)
docker rm atm-gateway
```

`docker stop` delivers SIGTERM directly to the JVM (exec-form `ENTRYPOINT`, JVM is PID 1),
which triggers Spring Boot's graceful shutdown (up to 65 s drain, per
`spring.lifecycle.timeout-per-shutdown-phase`).

### Container environment-variable overrides

The container reads the same placeholders as the host application (see
[Configuration](docs/configuration.md) for the complete verified list). The ones most
relevant to the container:

| Variable | Default | Effect |
|---|---|---|
| `SPRING_AOT_ENABLED` | `true` (set in image) | `false` runs in regular JVM mode |
| `ATM_HTTPS_PORT` | `8443` | Listener port |
| `ATM_HTTPS_ENABLED` | `true` | `false` disables TLS (plain HTTP on the same port) |
| `ATM_SSL_KEY_STORE` | `classpath:keystore.p12` | Keystore location (e.g. a mounted file path or `file:/certs/tls.p12`) |
| `ATM_SSL_KEY_STORE_PASSWORD` | `changeit` | Keystore password |
| `ATM_SSL_KEY_STORE_TYPE` | `PKCS12` | Keystore type |
| `ATM_SSL_KEY_ALIAS` | `atm-gateway` | Key alias |
| `ATM_SSL_CLIENT_AUTH` | `none` | mTLS switch (leave `none` until PKI rollout) |

Example with an external keystore:

```bash
docker run -d --name atm-gateway -p 8443:8443 \
  -e ATM_SSL_KEY_STORE=file:/certs/tls.p12 \
  -e ATM_SSL_KEY_STORE_PASSWORD="$KEY_STORE_PASSWORD" \
  -v /path/to/certs:/certs:ro \
  atm-gateway:25
```

> **Test keystore restriction:** the keystore baked into the image is the committed
> self-signed **test** keystore (password `changeit`, SAN `localhost`/`127.0.0.1`). It is
> fine for local testing only and must never be used in production — override
> `ATM_SSL_KEY_STORE`/`ATM_SSL_KEY_STORE_PASSWORD` with production TLS material mounted at
> runtime. No credentials or secrets are baked into the image. See
> [Configuration → HTTPS test keystore](docs/configuration.md#https-test-keystore-developmenttesting-only).

### Docker Compose deployment reference

For deployments, the root-level [`compose.yaml`](../compose.yaml) is a DevOps reference
that runs this same `atm-gateway:25` image with production-shaped configuration: resource
limits (2 GiB memory / 2 CPUs — **provisional**, pending load testing), JVM options
(`-XX:MaxRAMPercentage=50.0 -XX:+ExitOnOutOfMemoryError`), required-variable checks for
upstream addresses and the TLS keystore password, read-only keystore mounting, 65536 file
descriptors, and a 75 s SIGTERM grace period around the 65 s Spring drain. It changes
nothing in the image or application configuration. See
[Deployment](docs/deployment.md) for the full rationale, environment-variable reference,
monitoring recommendations, and the benchmarking plan.

## Test

There are no test sources in this module. `mvn -pl atm-gateway -am test` runs successfully
but exercises no tests.