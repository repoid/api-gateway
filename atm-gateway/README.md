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

## Run

```bash
# Default profile
java -jar atm-gateway/target/atm-gateway-1.0.0.jar

# dev profile (plain HTTP on port 8080 by default)
java -jar atm-gateway/target/atm-gateway-1.0.0.jar --spring.profiles.active=dev
```

Note: at the time of writing, packaged startup fails in environments where the environment
variables referenced by the imported route configuration are not set. Provide those variables
before starting the application; see [Configuration](docs/configuration.md) and
[Implementation Status](docs/implementation-status.md).

## Test

There are no test sources in this module. `mvn -pl atm-gateway -am test` runs successfully
but exercises no tests.