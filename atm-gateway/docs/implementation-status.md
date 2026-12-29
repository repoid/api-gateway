# Implementation Status

Honest inventory of what `atm-gateway` is today versus what the
`JAVA-TERMINAL-PROXY-SPECIFICATION.md` requires.

## Implemented

| Capability | Evidence |
|---|---|
| Spring Boot 4.2.0 / Java 25 application skeleton | `AtmGatewayApplication` (`@SpringBootApplication`) |
| Spring Cloud Gateway Server WebFlux 5.1.0 on the classpath | Via `cor-gateway` dependency (`spring-cloud-starter-gateway-server-webflux`, Spring Cloud 2026.0.0 BOM) |
| Actuator + Prometheus metrics on the classpath | Via `cor-gateway` dependencies |
| Executable boot jar build | `spring-boot-maven-plugin` `repackage`; `mvn -pl atm-gateway -am package` verified (exit 0) |
| HTTP/2 enabled | `server.http2.enabled: true` (both profiles) |
| TLS 1.2/1.3 protocol configuration | `server.ssl.enabled-protocols` (both profiles) |
| Port configuration with env overrides | `ATM_HTTPS_PORT` (8443), `ATM_DEV_PORT` (8080) |
| `dev` profile with TLS off by default | `application-dev.yml` (`ATM_DEV_HTTPS_ENABLED:false`) |
| Route configuration import mechanism | `spring.config.import: classpath:route.yml` / `route-dev.yml` (route file contents out of documentation scope) |
| Build-time AOT processing | `spring-boot:process-aot` + `copy-aot-output` in `atm-gateway/pom.xml`; generated sources/classes/resources are packaged into the boot jar and activate at runtime via `SPRING_AOT_ENABLED` |
| Docker image | Root `Dockerfile` (Corretto 25 Maven build image `api-gateway-build:25`, Maven 3.9.16 pinned + SHA-512 verified, full-reactor `mvn -B -ntp clean package` + CycloneDX SBOM via `cyclonedx-maven-plugin:makeAggregateBom`, Maven repo in a BuildKit cache mount `--mount=type=cache,target=/root/.m2`, base digest in `ARG CORRETTO_IMAGE`) and `atm-gateway/Dockerfile` (runtime image `atm-gateway:25`, same `amazoncorretto:25-alpine` digest via `ARG CORRETTO_IMAGE`, Spring Boot tools-jarmode layered extraction into 4 separate Docker layers — `dependencies`, `spring-boot-loader`, `snapshot-dependencies`, `application` — launched via `java -jar application.jar` (thin jar), ships `/app/sbom.cdx.xml` (104 components, CycloneDX 1.6), Docker `HEALTHCHECK` on `/actuator/health` (busybox wget, `--no-check-certificate` for the self-signed test cert), non-root `appuser`, `EXPOSE 8443`, `ENV SPRING_AOT_ENABLED=true`, default container-aware JVM ergonomics, no Maven/sources/fat JAR); repo-root `.dockerignore` |

## Verified behavior (at time of writing)

| Check | Result |
|---|---|
| `mvn -pl atm-gateway -am package -DskipTests` (offline) | **Passes** — produces `atm-gateway/target/atm-gateway-1.0.0.jar` with AOT-generated classes/resources bundled |
| Default-profile startup | **Passes** — starts on port 8443 using the committed test keystore (`classpath:keystore.p12`); `/actuator/health` returns UP |
| AOT-mode startup (`SPRING_AOT_ENABLED=true`) | **Passes** — context starts from generated AOT code (~2.7 s); health UP, metrics 200, route matching verified |
| Docker image (`docker build` + `docker run`) | **Passes** — health UP, Docker `HEALTHCHECK` reports `healthy`, graceful shutdown on SIGTERM (exit 143, ~2 s), runs as non-root `appuser` (uid 10001), SBOM present at `/app/sbom.cdx.xml`, heap adapts to container limits (`-m 512m` → `MaxHeapSize` 128 MiB), steady-state RSS ~240–255 MiB, startup→health ~3.5 s; trivy misconfig/secret scan clean (vuln DB unreachable from this network — workflow documented in README) |
| `dev`-profile startup | Not re-verified in this pass |
| Tests | No test sources exist; `mvn test` runs zero tests |

## Not implemented (specification requirements)

Everything below is required by the specification and absent from the codebase:

1. **Terminal authentication** — mTLS with per-terminal certificates, identity binding
   (cert terminal ID == payload terminal ID), or HMAC-SHA256 request signing
   (`X-Terminal-Id`/`X-Timestamp`/`X-Nonce`/`X-Signature`).
2. **Per-route timeouts and bulkheads** — SIP ≤ 55 s (reversals ≤ 12 s), NAJI ≤ 35 s,
   Health QR ≤ 2 s, Rahsam ≤ 20 s / 110 s, updates ≤ 170 s; per-upstream connection pools
   and concurrency limits. (Expressible via SCG route metadata/filters, but nothing is
   configured in this module's own files.)
3. **Zero-retry policy on financial traffic** — no retry filters configured.
4. **Idempotency cache** for `(TerminalId, STAN, RRN, MTI)`.
5. **Request size caps / allowlists** per domain (SIP 64 KB … Rahsam upload 110 MB).
6. **Rahsam & manifest URL rewriting** (Cmd `06`/`12`/`62`, `manifest.json`
   `downloadUrl` rewrite) — requires a custom filter.
7. **FTPS archival relay** (`POST /api/v1/files/archive` → FTPS `/in_file/...`) — requires
   custom code or a DMZ bastion.
8. **gRPC monitoring edge** — not served by this module.
9. **PCI log scrubbing / masking** — no logging configuration exists.
10. **TLS certificate provisioning** — no keystore/certificate anywhere in the repository;
    the default profile cannot start until one is supplied.
11. **Rate limiting / thundering-herd protection** for update ZIP distribution.
12. **Circuit breakers** for Profiler/Health/NAJI upstreams.

## Missing deployment information (unresolved)

| Item | Detail |
|---|---|
| Upstream base URIs | The `ATM_*_BASE_URL` keys in both profiles are **empty placeholders**; no upstream host/port exists in the repository. |
| TLS certificate | No `server.ssl.certificate`/keystore configured; required for the default profile to start. |
| Route file contents | `route.yml` / `route-dev.yml` are explicitly out of scope for this documentation; their routes, predicates, and upstream references were not analyzed. |
| Supervisor download path | The specification leaves the `system.downloadPackage` URL unresolved ("paths not fixed in source"); no decision is recorded in the repo. |
| Profiler screensaver path prefix | The specification shows `{prefix}` for legacy screensaver endpoints; both documented bases would need registration — unresolved in the repo. |
| Environment variables | The dev route import requires environment variables not defined anywhere in the repository (names/values unknown from this module's files). |

## Git state note

At the time of writing, `application.yml` carries **uncommitted modifications** and
`application-dev.yml`, `route.yml`, `route-dev.yml` are **untracked**. This documentation
describes the working-tree state of those files.