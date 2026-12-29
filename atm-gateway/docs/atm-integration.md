# ATM Integration

This document maps the terminal-facing and upstream requirements from the authoritative
**Java Terminal Proxy & Unified Service Gateway Specification**
(`JAVA-TERMINAL-PROXY-SPECIFICATION.md`, outside this repository) onto `atm-gateway`.

> **Important:** every endpoint, path, timeout, and limit below is a *specification
> requirement*. The module currently contains no route definitions in Java and no custom
> handlers; whether a given path is actually served depends on the externalized route
> configuration (out of scope for this documentation) and on upstream deployment values that
> are not present in the repository. Nothing here should be read as "implemented".

## Terminal-facing surface

Terminals (`.NET Framework 4.6.x`, Windows 7 x86) talk to the gateway over HTTPS/HTTP2 on a
single stable origin. They must never call bank services directly.

### 1. SIP / ISO 8583 banking (Domain 1)

- `POST /webatm/post-service` — JSON envelope `{"isoMsg":"<UPPERCASE_HEX>"}` carrying raw
  SadadCo/BMI binary ISO 8583 frames (no TCP length prefix; trailing `0x5A` pad byte).
- Legacy compatibility modes (if legacy/kiosk boxes use them):
  - `POST /portalserver/services/rest/atm` (`iso` mode, BAM CSV).
  - `POST /portalserver/services/rest/atm/txn` (`json` mode, structured JSON).
- 73 operations across MTI `2xxx` series (init `2800`, PIN `2100`, cash `2200`, reversal
  `2420`, settlement `2520`, replenishment `2620`, …).
- **Byte-integrity rule (critical):** the gateway must forward `isoMsg` verbatim and return
  the SIP response verbatim. Any byte mutation breaks the hardware EPP MAC and produces
  `DE 39 = 9116` on 100% of transactions.
- Timeout budget: terminal waits 65 s; the proxy upstream read timeout must be ≤ 55 s
  (reversals `2420/2421`: ≤ 12 s) so the terminal gets a deterministic response before its
  own cancellation timer.
- **Zero retries** on financial MTIs (`2200`/`1200`) — double-debit risk.

### 2. Portal value-added REST (Domain 2)

- NAJI police inquiries — 9 `POST` endpoints under `/webatm/naji/*`
  (`plates`, `vehicleviolation-list`, `vehicleviolation-aggregation`,
  `vehicle-document-status`, `driving_licence-status`, `negative-license-score`,
  `passport-status`, `countryleaving-forbidden-status`, `vehicleviolation-photo`).
  Note the exact British spelling `licence`. Upstream timeout ≤ 35 s, zero retries
  (a failed NAJI call triggers an automatic SIP `2420` fee reversal at the terminal).
- Paya / interbank mobile registration — `POST /webatm/register-phonenumber`,
  explicit 15 s upstream timeout.
- Health QR — `POST /health/v1/getBarcode` (JSON, ≤ 8–10 s) and
  `POST /health/v1/getBarcodeInfo` (**`Content-Type: text/plain`**, raw barcode body,
  ≤ 2 s because the terminal timeout is 2.5 s).

### 3. Fleet profiler & customer profile (Domain 3)

- Legacy profiler config — `POST /api/config` (or
  `/portalserver/services/rest/atm/config`), with `GET` fallback on `405`; must preserve
  `ETag` / `304 Not Modified`; ≤ 4 MB; ≤ 8 s.
- Legacy screensavers list / image — `POST {prefix}/getScreenSavers`,
  `POST {prefix}/getScreenSaverImageBase64`; ≤ 8 MB / ≤ 2 MB; ≤ 3.5 s.
- Modern fleet profile — `GET /api/v1/terminals/{terminalId}/profile`; if upstream sends
  `X-Profile-Signature` (HMAC-SHA256), the gateway **must not re-serialize** the JSON —
  the signature is verified over exact raw response bytes.
- Customer profile (5 operations) — legacy portal paths and modern
  `/api/v1/customers/*` paths (`profile/lookup`, `score`, `defaults`,
  `address-book/query`, `address-book`); ≤ 4 s upstream; PAN must be masked in logs.

### 4. Rahsam TMS (Domain 4)

- `POST /rahsam-api/worker/v1/notification` — identity envelope + up to 20 telemetry tags.
  **Must preserve HTTP `210`** (command-pending signal), `409`, `435`, `436`, `437`
  verbatim, and the `responseDateTime` epoch-ms value (terminals sync OS clock from it).
- `POST /rahsam-api/command-worker/v1/command/request` and `.../command/result` —
  ≤ 20 s upstream timeout; terminal retries with a fresh `requestId` (gateway must not add
  its own retries).
- `POST /rahsam-api/command-worker/v1/files/upload` — `multipart/form-data`, ZIP up to
  100 MB; must stream without heap buffering; ≤ 110 s upstream timeout.
- Legacy ISO-over-HTTP mode (only if `RAHSAM_PROTOCOL=iso`):
  `POST /worker/inbound/controller/catchNotification`,
  `POST /worker/inbound/controller/commandRequest`.
- Rahsam commands `06`/`12`/`62` carry download URLs that must be rewritten to point at the
  gateway (URL rewriting is an application concern, not something static routing can do).

### 5. Updates, screensavers & config pull (Domain 5)

- `GET /updates/manifest.json` — manifest; package `url`/`downloadUrl` fields must be
  rewritten to gateway-relative URLs while keeping `fileName` and `sha256` exact.
- `GET /updates/{packageName}` — ZIP up to 250 MB; stream verbatim (RSA-2048 signature +
  SHA-256 verified by the terminal); ≤ 170 s upstream timeout; support `Content-Length`
  and optional `Range`.
- `GET /updates/{packageName}.sha256` — 64-char hex sidecar.
- Screensaver slides (Rahsam Cmd 12): binary image ≤ 10 MB, 15 s.
- Remote config file (Cmd 62): flat JSON or `KEY=VALUE`, ≤ 2 MB, 15 s.
- The specification does **not** fix the URL for the supervisor
  `system.downloadPackage` flow; it is an open question (see
  [Implementation Status](implementation-status.md)).

### 6. Archival upload relay (Domain 6)

- Terminals currently upload directly via FTPS (port 990). The specification recommends an
  HTTPS relay: `POST /api/v1/files/archive` (`multipart/form-data` with `terminalId`,
  `scenario`, `kind`, `date`, `fileName`, `sha256`, `file`), forwarded asynchronously to the
  bank FTPS tree `/in_file/...`.
- This is a protocol bridge (HTTP → FTPS), not something a declarative HTTP route can
  express; it requires custom code or a separate DMZ FTPS bastion.

### 7. Monitoring gRPC (Domain 7) — not served here

- Three bidirectional HTTP/2 gRPC streams (`ConnectTunnel`, `ManagementTunnel`,
  `StreamDeviceDesktop`) defined in `monitoring.proto`.
- This module is an HTTP/1.1+HTTP/2 *REST* gateway; gRPC bidi streaming, RBAC on VNC/RDP
  tunnels, and the `RahsamGrpcClient` plaintext-HTTP/2 security gap are out of scope for
  `atm-gateway` as built. The specification requires TLS/mTLS and RBAC before any gRPC is
  exposed.

### 8. Remote WebView2 portal UI (Domain 8)

- `WEBATM_UI_URL` must resolve to the gateway's single stable HTTPS origin (the shell
  enforces a strict scheme+host+port allowlist and drops to offline fallback on
  cross-origin redirects).
- `./screensaver.json` must be served with `Cache-Control: no-store`.

## Upstream domains

The specification defines eight upstream domains behind independent bulkheads:

| # | Domain | Transport | Terminal timeout | Max payload | Retries |
|---|---|---|---|---|---|
| 1 | SIP ISO 8583 | HTTP(S) POST JSON | 65 s (15 s reversal) | 512 KB resp | Never |
| 2 | NAJI / Paya / Health REST | HTTP(S) POST | 40 s / 15 s / 2.5 s | 512 KB | Never |
| 3 | Profiler & Customer Profile | HTTP(S) POST/GET | 10 s / 4 s / 5 s | 4–8 MB | 1× on idempotent reads |
| 4 | Rahsam TMS | HTTP(S) JSON + multipart | 25 s / 120 s | 100 MB upload | ATM-side only |
| 5 | Updates / assets / UI | HTTP(S) GET | 15 s / 180 s | 250 MB ZIP | 1× on connect fail |
| 6 | Archival relay (FTPS) | FTPS 990 → relay | 30 s/file | 200–1000 files | Yes (idempotent put) |
| 7 | Monitoring gRPC | HTTP/2 bidi gRPC | keepalive 15 s/5 s | 16 MB msg | Stream reconnect |
| 8 | Remote WebView2 UI | HTTPS GET | 15 s splash | static | Yes |

**Upstream base URIs are not present in this repository.** The application configuration
declares placeholder keys for them (e.g. `ATM_SIP_BASE_URL`, `ATM_RAHASAM_BASE_URL`) with
no values; see [Configuration](configuration.md). Any concrete upstream host/port must come
from deployment environment, not from the codebase.

## Specification → module mapping summary

| Spec requirement | Where it would live | Current state |
|---|---|---|
| HTTP route forwarding (paths above) | Externalized route configuration | Route files exist but are out of documentation scope; contents not verified here |
| Per-route timeouts (`connect-timeout`, `response-timeout`) | Route metadata in gateway config | Not implemented in code; expressible via SCG 5.1.0 route metadata |
| Byte-for-byte `isoMsg` / `X-Profile-Signature` / ZIP passthrough | Framework default behaviour (no body filters) | Satisfied by absence of body-mutating filters; must be preserved by any future filter |
| Status-code preservation (210, 409, 435–437, 304) | Framework default behaviour | Satisfied by default; no status-rewriting filters present |
| Terminal identity binding (mTLS or HMAC headers) | Custom filter | **Not implemented** |
| Idempotency cache, rate limiting, circuit breakers | SCG filters / Redis | **Not implemented** |
| Rahsam/manifest URL rewriting | Custom filter | **Not implemented** |
| FTPS archival relay | Custom code or DMZ bastion | **Not implemented** |
| gRPC monitoring edge | Separate gRPC-aware edge | **Not in this module** |
| PCI log scrubbing | Logging configuration/filter | **Not implemented** |