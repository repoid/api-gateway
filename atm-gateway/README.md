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
- Container image: [`Dockerfile`](Dockerfile) (multi-stage, `amazoncorretto:25-alpine`
  runtime) with the matching root-level [`.dockerignore`](../.dockerignore); build context
  is the repository root — see [Docker](#docker).

## Documentation

| Document | Subject |
|---|---|
| [Architecture](docs/architecture.md) | Components, request lifecycle, Spring Cloud Gateway integration |
| [ATM Integration](docs/atm-integration.md) | Terminal-facing interfaces, backend domains, specification mapping |
| [Configuration](docs/configuration.md) | Verified property reference and environment overrides |
| [Security](docs/security.md) | Implemented transport behaviour and outstanding security requirements |
| [Implementation Status](docs/implementation-status.md) | Implemented vs. planned vs. unresolved |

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

The image is built from [`atm-gateway/Dockerfile`](Dockerfile). The **build context is the
repository root** (the Docker build resolves the multi-module reactor: root `pom.xml`,
`cor-gateway`, `atm-gateway`), so always build from the repository root with `-f`:

```bash
# From the repository root
docker build -f atm-gateway/Dockerfile -t atm-gateway:1.0.0 .
```

The Dockerfile is a two-stage build:

1. **Build stage** (`maven:3.9-eclipse-temurin-25`): runs the same Maven reactor build
   (`mvn -pl atm-gateway -am package`), including AOT processing. Dependency coordinates
   are copied first so source-only changes reuse the cached dependency layer.
2. **Runtime stage** (`amazoncorretto:25-alpine`): contains only the fat jar
   (`/app/app.jar`), runs as the non-root user `appuser` (uid/gid 10001), exposes `8443`,
   and sets `SPRING_AOT_ENABLED=true` so the container starts in AOT mode. No Maven,
   sources, or build files are present in the runtime image.

Run the container with the HTTPS port published:

```bash
docker run -d --name atm-gateway -p 8443:8443 atm-gateway:1.0.0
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
  atm-gateway:1.0.0
```

> **Test keystore restriction:** the keystore baked into the image is the committed
> self-signed **test** keystore (password `changeit`, SAN `localhost`/`127.0.0.1`). It is
> fine for local testing only and must never be used in production — override
> `ATM_SSL_KEY_STORE`/`ATM_SSL_KEY_STORE_PASSWORD` with production TLS material mounted at
> runtime. No credentials or secrets are baked into the image. See
> [Configuration → HTTPS test keystore](docs/configuration.md#https-test-keystore-developmenttesting-only).

## Test

There are no test sources in this module. `mvn -pl atm-gateway -am test` runs successfully
but exercises no tests.