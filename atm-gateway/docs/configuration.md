# Configuration

This document describes the configuration that **actually exists** in this module's source
tree. Nothing is invented: every property below is present in a file in the repository.

> Route definitions loaded through `spring.config.import` (`route.yml`, `route-dev.yml`) are
> explicitly out of scope for this documentation and are not described here.

## Files

| File | Profile | Tracked in git |
|---|---|---|
| `src/main/resources/application.yml` | default | Modified in working tree (uncommitted changes at time of writing) |
| `src/main/resources/application-dev.yml` | `dev` | Untracked (new, uncommitted) |

## Default profile (`application.yml`)

```yaml
spring:
  application:
    name: atm-gateway
  config:
    import: classpath:route.yml

server:
  port: ${ATM_HTTPS_PORT:8443}
  http2:
    enabled: true
  ssl:
    enabled: ${ATM_HTTPS_ENABLED:true}
    enabled-protocols:
      - TLSv1.2
      - TLSv1.3

ATM_SIP_BASE_URL:
ATM_PORTAL_BASE_URL:
ATM_PORTAL_REST_BASE_URL:
ATM_PROFILER_BASE_URL:
ATM_CUSTOMER_BASE_URL:
ATM_RAHASAM_BASE_URL:
ATM_UPDATE_BASE_URL:
ATM_ARCHIVE_BASE_URL:
ATM_UI_BASE_URL:
```

### Property reference

| Property | Value / default | Purpose |
|---|---|---|
| `spring.application.name` | `atm-gateway` | Application identifier (logs, metrics tags). Overrides the `core-gateway` name inherited from the `cor-gateway` jar's own `application.yml`, which loses on the packaged classpath. |
| `spring.config.import` | `classpath:route.yml` | Imports the externalized route definition file. **Contents out of scope.** If the file is absent, startup fails (the import is not `optional:`). |
| `server.port` | `${ATM_HTTPS_PORT:8443}` | Listener port; overridable via the `ATM_HTTPS_PORT` environment variable, default `8443`. |
| `server.http2.enabled` | `true` | Enables HTTP/2 on the Netty listener (required for terminal HTTP/2 traffic). |
| `server.ssl.enabled` | `${ATM_HTTPS_ENABLED:true}` | TLS termination; overridable via `ATM_HTTPS_ENABLED`, default `true`. |
| `server.ssl.enabled-protocols` | `TLSv1.2`, `TLSv1.3` | Protocol allowlist. TLS 1.2 is required for Windows 7 Schannel terminals; TLS 1.3 is additionally enabled. |

### Placeholder upstream keys

The nine top-level keys `ATM_SIP_BASE_URL`, `ATM_PORTAL_BASE_URL`,
`ATM_PORTAL_REST_BASE_URL`, `ATM_PROFILER_BASE_URL`, `ATM_CUSTOMER_BASE_URL`,
`ATM_RAHASAM_BASE_URL`, `ATM_UPDATE_BASE_URL`, `ATM_ARCHIVE_BASE_URL`, `ATM_UI_BASE_URL`
are declared with **empty (null) values**. They are not bound to any `@ConfigurationProperties`
class in this module and have no effect as written; they appear to be placeholders for the
upstream base URIs required by the specification (SIP, Portal, Profiler, Customer, Rahsam,
Updates, Archive, UI). **No upstream base URI is defined anywhere in the repository.**

Note: these are literal YAML keys, *not* `${...}` environment-variable references. As
written, setting an environment variable of the same name does not substitute into them;
they would need to be referenced (e.g. `${ATM_SIP_BASE_URL}`) inside the route
configuration to take effect.

## `dev` profile (`application-dev.yml`)

Activated with `--spring.profiles.active=dev` (or `SPRING_PROFILES_ACTIVE=dev`). Uses
`spring.config.activate.on-profile: dev`.

```yaml
spring:
  config:
    activate:
      on-profile: dev
    import: classpath:route-dev.yml
  application:
    name: atm-gateway

server:
  port: ${ATM_DEV_PORT:8080}
  http2:
    enabled: true
  ssl:
    enabled: ${ATM_DEV_HTTPS_ENABLED:false}
    enabled-protocols:
      - TLSv1.2
      - TLSv1.3
```

### Property reference

| Property | Value / default | Purpose |
|---|---|---|
| `spring.config.import` | `classpath:route-dev.yml` | Dev route definition file. **Contents out of scope.** |
| `server.port` | `${ATM_DEV_PORT:8080}` | Dev listener port; env override `ATM_DEV_PORT`, default `8080`. |
| `server.ssl.enabled` | `${ATM_DEV_HTTPS_ENABLED:false}` | TLS **disabled by default** in dev; env override `ATM_DEV_HTTPS_ENABLED`. |

The `dev` file also repeats the same nine empty `ATM_*_BASE_URL` placeholder keys.

## Environment variables actually referenced

| Variable | Used by | Default |
|---|---|---|
| `ATM_HTTPS_PORT` | default profile `server.port` | `8443` |
| `ATM_HTTPS_ENABLED` | default profile `server.ssl.enabled` | `true` |
| `ATM_DEV_PORT` | `dev` profile `server.port` | `8080` |
| `ATM_DEV_HTTPS_ENABLED` | `dev` profile `server.ssl.enabled` | `false` |

Standard Spring Boot variables (`SPRING_PROFILES_ACTIVE`, `SERVER_PORT`, etc.) also apply
but are not explicitly referenced by these files.

## Spring Cloud Gateway properties

No `spring.cloud.gateway.server.webflux.*` properties are set in this module. All gateway
behaviour (routes, predicates, filters, timeouts) would come from the imported route files
(out of scope) or from future configuration.

## Actuator / metrics

`cor-gateway` brings `spring-boot-starter-actuator` and
`micrometer-registry-prometheus` onto the classpath. No endpoint exposure or management
properties are configured in this module, so Spring Boot defaults apply (health endpoint
exposed over HTTP; Prometheus registry available at the default `/actuator/prometheus`
path once exposure is enabled — exposure is **not** currently configured).

## Known startup constraints (verified)

1. **Default profile fails without TLS material.** `server.ssl.enabled` defaults to `true`
   but no `server.ssl.certificate`/`key-store` is configured anywhere in the repository.
   Verified startup error: `SSL is enabled but no trust material is configured for the
   default host`. A certificate/key pair (or `ATM_HTTPS_ENABLED=false`) must be supplied
   before the default profile can start.
2. **Route imports must resolve.** Both profiles import a route file from the classpath;
   the imported files must exist and any variables they reference must be provided, or
   context initialization fails.
3. **Upstream base URIs are undefined.** The `ATM_*_BASE_URL` placeholders have no values;
   any route referencing them will fail to bind until real values are supplied.