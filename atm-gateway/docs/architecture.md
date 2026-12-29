# Architecture

## Overview

`atm-gateway` is a **Spring Cloud Gateway Server WebFlux** application. It is a reactive
(non-blocking) edge proxy: it terminates terminal connections on Netty, matches requests
against configured routes, and forwards them to upstream bank services using the Reactor
Netty HTTP client. There is no servlet stack, no blocking I/O, and no custom gateway code in
this module — the entire request pipeline is provided by Spring Boot / Spring Cloud Gateway
auto-configuration.

```mermaid
flowchart LR
    subgraph Terminal["ATM / Kiosk Terminal (.NET)"]
        AGENT["WebAtm.Business.Agent.exe"]
        SHELL["WebAtm.Shell (WebView2)"]
    end

    subgraph AtmGateway["atm-gateway (this module)"]
        NETTY["Netty HTTP/2 listener<br/>(TLS 1.2 / 1.3)"]
        SCG["Spring Cloud Gateway<br/>route predicates + filters"]
        CLIENT["Reactor Netty HttpClient"]
        NETTY --> SCG --> CLIENT
    end

    subgraph Upstreams["Internal bank upstreams"]
        SIP["SIP / ISO 8583"]
        REST["NAJI / Paya / Health REST"]
        PROF["Profiler / Customer Profile"]
        RAHSAM["Rahsam TMS"]
        UPD["Updates / Assets / UI"]
    end

    AGENT --> NETTY
    SHELL --> NETTY
    CLIENT --> SIP & REST & PROF & RAHSAM & UPD
```

## Components

### `AtmGatewayApplication`

The only Java class in the module
(`src/main/java/ir/bmi/atm/gateway/AtmGatewayApplication.java`):

```java
@SpringBootApplication
public class AtmGatewayApplication {
    static void main(String... args) {
        SpringApplication.run(AtmGatewayApplication.class, args);
    }
}
```

It relies entirely on Spring Boot auto-configuration. There are no `@Configuration`,
`@Component`, or gateway-filter classes in this module.

### `cor-gateway` (library dependency)

`atm-gateway` depends on `ir.bmi:cor-gateway:1.0.0`. `cor-gateway` is packaged as a **plain
jar** (its `spring-boot-maven-plugin` uses classifier `exec`, so the main artifact stays a
library) and contributes:

- `spring-cloud-starter-gateway-server-webflux` — the reactive gateway engine
  (`spring-cloud-gateway-server-webflux` 5.1.0, property namespace
  `spring.cloud.gateway.server.webflux.*`).
- `spring-boot-starter-actuator` — health and operational endpoints.
- `micrometer-registry-prometheus` — Prometheus metrics export.

`atm-gateway` does not subclass, override, or reconfigure any `cor-gateway` class. The two
applications (`CoreGatewayApplication`, `AtmGatewayApplication`) are independent entry
points; only one runs per deployment.

Note: `cor-gateway`'s own `application.yml` sets `spring.application.name: core-gateway`.
When packaged into the `atm-gateway` boot jar, the application's own
`BOOT-INF/classes/application.yml` takes precedence on the classpath, so the running app
identifies itself as `atm-gateway`.

### Route configuration

Routes are not defined in Java. `application.yml` imports route definitions with
`spring.config.import: classpath:route.yml` (and the `dev` profile imports
`classpath:route-dev.yml`). The contents of those route files are outside the scope of this
documentation; see [Configuration](configuration.md) for how the import is wired.

## Request lifecycle

A terminal request is processed as follows (all stages are framework-provided):

```mermaid
sequenceDiagram
    participant T as Terminal
    participant N as Netty (HTTP/2, TLS)
    participant G as Spring Cloud Gateway
    participant U as Upstream service

    T->>N: HTTPS request (e.g. POST /webatm/post-service)
    N->>G: Decoded ServerWebExchange
    G->>G: Route predicate matching (path/method/header)
    G->>G: GatewayFilter chain (per-route filters)
    G->>U: Forward via Reactor Netty HttpClient
    U-->>G: Upstream response
    G-->>T: Response relayed (status, headers, body)
```

1. **Transport.** The Netty reactive server accepts HTTP/2 connections
   (`server.http2.enabled: true`). TLS is configured per profile
   (`server.ssl.*`; see [Security](security.md)).
2. **Routing.** `RoutePredicateHandlerMapping` matches the exchange against the configured
   routes using `Path`, `Method`, and header predicates.
3. **Filtering.** The matched route's `GatewayFilter` chain runs (e.g. retries, request
   size, circuit breaker — whatever the route configuration declares).
4. **Forwarding.** `NettyRoutingFilter` (the routing filter of
   `spring-cloud-gateway-server-webflux`) opens the upstream connection with the Reactor
   Netty `HttpClient` and streams request/response bodies. Per-route outbound tuning is
   expressed through route metadata such as `connect-timeout` and `response-timeout`
   (milliseconds), which the routing filter honours natively.
5. **Response.** The upstream response — including non-standard status codes such as HTTP
   `210`, `409`, `435`–`437`, and `304` — is relayed to the terminal. The gateway performs
   no body re-serialization, which is required by the specification's byte-integrity rules
   (see [ATM Integration](atm-integration.md)).

## Threading and scalability model

- Fully reactive: a small event-loop pool handles all connections; suitable for the
  specification's target of 40,000+ terminals.
- Streaming: request/response bodies are streamed, so large payloads (Rahsam uploads up to
  100 MB, update ZIPs up to 250 MB) are not buffered in heap by the framework default.
- Bulkheads: the specification calls for per-upstream connection pools and concurrency
  limits. These are deployment/runtime concerns (connection providers, semaphores,
  circuit breakers) that would be expressed through gateway configuration/filters; none are
  implemented in this module's code today.

## What is *not* in this module

- No custom filters, predicates, or `GlobalFilter` implementations.
- No authentication/authorization filters (specification requires terminal identity
  binding — see [Security](security.md)).
- No idempotency cache, rate limiter, or PCI log scrubbing code.
- No gRPC handling; the specification's monitoring gRPC domain
  (`DeviceTunnelService`) is not served by this HTTP gateway.