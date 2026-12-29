# Configuration

This document describes the configuration that **actually exists** in this module's source
tree. Nothing is invented: every property below is present in a file in the repository.

> Route definitions loaded through `spring.config.import` (`route.yml`, `route-dev.yml`) are
> explicitly out of scope for this documentation and are not described here.

## Files

| File | Profile | Tracked in git |
|---|---|---|
| `src/main/resources/application.yml` | default | Yes |
| `src/main/resources/application-dev.yml` | `dev` | Yes |
| `src/main/resources/route.yml` | default (imported) | Yes |
| `src/main/resources/keystore.p12` | — (TLS test material) | Yes (development/testing only, see below) |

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

Complete list of `${VAR:default}` placeholders present in `application.yml`
(`application-dev.yml` is currently an identical copy, so the same variables apply to both
profiles):

| Variable | Used by | Default |
|---|---|---|
| `ATM_HTTPS_PORT` | `server.port` | `8443` |
| `ATM_HTTPS_ENABLED` | `server.ssl.enabled` | `true` |
| `ATM_SSL_KEY_STORE` | `server.ssl.key-store` | `classpath:keystore.p12` |
| `ATM_SSL_KEY_STORE_PASSWORD` | `server.ssl.key-store-password` | `changeit` |
| `ATM_SSL_KEY_STORE_TYPE` | `server.ssl.key-store-type` | `PKCS12` |
| `ATM_SSL_KEY_ALIAS` | `server.ssl.key-alias` | `atm-gateway` |
| `ATM_SSL_CLIENT_AUTH` | `server.ssl.client-auth` | `none` |
| `ATM_POOL_MAX_CONNECTIONS` | `spring.cloud.gateway.server.webflux.httpclient.pool.max-connections` | `4000` |
| `ATM_SIP_BASE_URL` | `atm.upstreams.sip-base-url` | `http://10.0.16.136:30158` |
| `ATM_PORTAL_BASE_URL` | `atm.upstreams.portal-base-url` | `http://10.0.16.136:8080` |
| `ATM_HEALTH_BASE_URL` | `atm.upstreams.health-base-url` (falls back to `ATM_PORTAL_REST_BASE_URL`) | `http://10.0.16.136:30558` |
| `ATM_PORTAL_REST_BASE_URL` | fallback for `ATM_HEALTH_BASE_URL` | — |
| `ATM_PROFILER_BASE_URL` | `atm.upstreams.profiler-base-url` | `http://10.0.16.136:30558` |
| `ATM_CUSTOMER_BASE_URL` | `atm.upstreams.customer-base-url` | `http://10.0.16.136:30558` |
| `ATM_RAHSAM_BASE_URL` | `atm.upstreams.rahsam-worker-base-url` (falls back to `ATM_RAHASAM_BASE_URL`) | `http://10.0.16.136:32300` |
| `ATM_RAHASAM_BASE_URL` | legacy fallback for `ATM_RAHSAM_BASE_URL` | — |
| `ATM_RAHSAM_COMMAND_BASE_URL` | `atm.upstreams.rahsam-command-base-url` | `http://10.0.16.136:32503` |
| `ATM_RAHSAM_LEGACY_BASE_URL` | `atm.upstreams.rahsam-legacy-base-url` | `http://10.0.16.136:32306` |
| `ATM_UPDATE_BASE_URL` | `atm.upstreams.update-base-url` | `https://updates.bank.local` |
| `ATM_MONITORING_GRPC_BASE_URL` | `atm.upstreams.monitoring-grpc-base-url` | `http://192.168.31.59:8000` |
| `ATM_UI_BASE_URL` | `atm.upstreams.ui-base-url` | `http://127.0.0.1:1` |
| `ATM_ARCHIVE_MODE` | `atm.archive.mode` | `ftps` |
| `ATM_ARCHIVE_MAX_FILE_MB` | `atm.archive.max-file-size-mb` | `100` |
| `ATM_ARCHIVE_FTPS_HOST` | `atm.archive.ftps.host` | `89.235.64.46` |
| `ATM_ARCHIVE_FTPS_PORT` | `atm.archive.ftps.port` | `990` |
| `ATM_ARCHIVE_FTPS_TLS` | `atm.archive.ftps.explicit-tls` | `true` |
| `ATM_ARCHIVE_FTPS_USER` | `atm.archive.ftps.username` | *(empty — inject at runtime)* |
| `ATM_ARCHIVE_FTPS_PASSWORD` | `atm.archive.ftps.password` | *(empty — inject at runtime)* |

Standard Spring Boot variables (`SPRING_PROFILES_ACTIVE`, `SERVER_PORT`, etc.) also apply
but are not explicitly referenced by these files. The Docker image additionally honours
`SPRING_AOT_ENABLED` (see [README → Docker](../README.md#docker)).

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

## HTTPS test keystore (development/testing only)

> **WARNING — development and testing use only.** The committed
> `src/main/resources/keystore.p12` contains a **self-signed** certificate and its private
> key. It is **not suitable for production**: the certificate is not issued by a trusted
> certificate authority, the private key is public to everyone with repository access, and
> the committed password (`changeit`) is not a production secret. **The committed keystore
> must never be reused in production.** Production must use an organization-approved
> certificate with a securely provisioned private key (for example from a vault or a K8s
> Secret mounted via `ATM_SSL_KEY_STORE`).

### What is committed

| Item | Value |
|---|---|
| File | `atm-gateway/src/main/resources/keystore.p12` |
| Format | PKCS12 |
| Alias | `atm-gateway` |
| Key algorithm | RSA 3072-bit, signature `SHA256withRSA` |
| Subject | `CN=localhost, OU=Development, O=BMI, C=IR` |
| SubjectAlternativeName | `DNS:localhost`, `IP:127.0.0.1` |
| Password | `changeit` (test-only, overridable) |
| Validity | 1 year from generation date |

The SAN entries are why the certificate is accepted for both `https://localhost:8443` and
`https://127.0.0.1:8443`: TLS hostname verification checks the SAN extension, and this
certificate lists both the `localhost` DNS name and the `127.0.0.1` IP address.

### Configuration

The default profile (`application.yml`, and identically `application-dev.yml`) references
the keystore through environment variables with test-friendly defaults:

```yaml
server:
  ssl:
    enabled: ${ATM_HTTPS_ENABLED:true}
    key-store: ${ATM_SSL_KEY_STORE:classpath:keystore.p12}
    key-store-password: ${ATM_SSL_KEY_STORE_PASSWORD:changeit}
    key-store-type: ${ATM_SSL_KEY_STORE_TYPE:PKCS12}
    key-alias: ${ATM_SSL_KEY_ALIAS:atm-gateway}
    client-auth: ${ATM_SSL_CLIENT_AUTH:none}
```

Environment-variable overrides: `ATM_SSL_KEY_STORE`, `ATM_SSL_KEY_STORE_PASSWORD`,
`ATM_SSL_KEY_STORE_TYPE`, `ATM_SSL_KEY_ALIAS`, `ATM_SSL_CLIENT_AUTH`,
`ATM_HTTPS_ENABLED` (set to `false` to disable TLS entirely), `ATM_HTTPS_PORT`.

With `client-auth: none` the gateway does not request or verify client certificates, so
**no truststore is required** — the (currently commented-out) `trust-store` properties in
`application.yml` are only needed once per-terminal mTLS (`client-auth: need`) is rolled
out. A *keystore* holds the server's own certificate + private key (what the gateway
presents); a *truststore* holds the certificates the server trusts (what it verifies
against). With `client-auth: none` there is nothing for the server to verify.

### Inspecting the keystore

```bash
keytool -list -v \
  -keystore atm-gateway/src/main/resources/keystore.p12 \
  -storetype PKCS12 \
  -storepass changeit
```

This prints the alias, subject, issuer, validity period, SAN entries, key algorithm, and
fingerprints.

### Starting and testing HTTPS locally

Build and start the application (from the repository root):

```bash
mvn -f atm-gateway/pom.xml spring-boot:run
```

Then verify the HTTPS health endpoint:

```bash
curl -k https://localhost:8443/actuator/health
```

Expected response: `{"status":"UP"}` (health details are suppressed for unauthenticated
callers).

`curl -k` (`--insecure`) is needed because the certificate is **self-signed**: curl
validates the server certificate against its trusted CA bundle, and a self-signed
certificate is not in that bundle, so verification would fail with
`SSL: no alternative certificate subject name matches...` / `self signed certificate`
errors. `-k` skips that verification. It is acceptable for local testing against this
known test certificate; it must never be used against production.

### Generating a replacement test keystore

If the committed keystore is lost, expires, or needs to be regenerated (for example with
a different hostname), generate a new one with the same parameters:

```bash
keytool -genkeypair \
  -alias atm-gateway \
  -keyalg RSA -keysize 3072 \
  -sigalg SHA256withRSA \
  -storetype PKCS12 \
  -keystore atm-gateway/src/main/resources/keystore.p12 \
  -storepass changeit \
  -dname "CN=localhost, OU=Development, O=BMI, C=IR" \
  -ext "SAN=dns:localhost,ip:127.0.0.1" \
  -validity 365
```

After regenerating, keep the alias (`atm-gateway`) and password (`changeit`) unchanged so
the defaults in `application.yml` continue to match, or adjust the `ATM_SSL_*` environment
variables accordingly.

## Known startup constraints (verified)

1. **Default profile requires TLS material.** `server.ssl.enabled` defaults to `true`. A
   test keystore (`classpath:keystore.p12`, alias `atm-gateway`) is now committed for
   development use — see "HTTPS test keystore" above — so the default profile starts out of
   the box. For production, override `ATM_SSL_KEY_STORE`/`ATM_SSL_KEY_STORE_PASSWORD` (or
   set `ATM_HTTPS_ENABLED=false`).
2. **Route imports must resolve.** Both profiles import a route file from the classpath;
   the imported files must exist and any variables they reference must be provided, or
   context initialization fails.
3. **Upstream base URIs are undefined.** The `ATM_*_BASE_URL` placeholders have no values;
   any route referencing them will fail to bind until real values are supplied.