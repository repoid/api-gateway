# Security and Transport

This document separates **implemented** behaviour (what the current source actually does)
from **specified but not implemented** requirements (from
`JAVA-TERMINAL-PROXY-SPECIFICATION.md`).

## Implemented

### Transport

| Behaviour | Evidence |
|---|---|
| TLS termination with **TLS 1.2 and TLS 1.3** enabled | `server.ssl.enabled-protocols: [TLSv1.2, TLSv1.3]` in both `application.yml` and `application-dev.yml` |
| TLS enabled by default in the default profile | `server.ssl.enabled: ${ATM_HTTPS_ENABLED:true}` |
| TLS disabled by default in the `dev` profile | `server.ssl.enabled: ${ATM_DEV_HTTPS_ENABLED:false}` |
| **HTTP/2** enabled on the listener | `server.http2.enabled: true` in both profiles |

### Not implemented (verified by failed startup)

Although TLS is *configured*, **no certificate or keystore exists anywhere in the
repository**. Starting the default profile fails with:

```
SSL is enabled but no trust material is configured for the default host
```

So today the module cannot actually serve TLS traffic until a certificate/key pair is
provided through deployment configuration (`server.ssl.certificate` /
`server.ssl.certificate-private-key`, or a keystore). The `dev` profile runs plain HTTP on
port 8080 by default.

### Application-level security

**None.** The module contains a single `@SpringBootApplication` class and no filters,
security configuration, or authentication code of any kind.

## Specified but not implemented

The specification (`JAVA-TERMINAL-PROXY-SPECIFICATION.md`, §2, §10.2) requires the following
before production. None of it exists in code today:

### 1. Terminal authentication & anti-spoofing

- **Option A (recommended): per-terminal mTLS.** Unique X.509 client certificate per
  terminal (`CN=<terminalId>`), plus a mandatory identity-binding check on every request:
  the certificate's terminal ID must match the payload's terminal identifier
  (SIP DE 41, NAJI/Paya `terminalNumber`, Profiler `terminalId`, Rahsam envelope
  `terminalId`). Mismatch → HTTP `403` + SOC alert.
- **Option B (phased): per-terminal HMAC-SHA256 request signing** with headers
  `X-Terminal-Id`, `X-Timestamp` (±60 s drift), `X-Nonce` (single-use, 120 s TTL),
  `X-Signature`.
- Neither is implementable with static routes alone; both need custom gateway filters.
- Win7 Schannel constraint: terminals support **TLS 1.2 only** (no TLS 1.3), with specific
  ECDHE-RSA cipher suites; TLS 1.0/1.1, RC4, 3DES, NULL, export ciphers must stay disabled.
  The current `enabled-protocols` list is compatible but cipher-suite selection is not
  configured.

### 2. Upstream secret isolation

- Upstream credentials (`Authorization`, `X-Api-Key`, FTPS passwords) must be injected by
  the gateway on the proxy→upstream hop only, from Vault/KMS — never present on terminals.
  No such injection exists; no upstream URIs or credentials are defined in the repository.

### 3. Financial controls

- Zero proxy retries on financial MTIs (`2200`/`1200`) and NAJI REST calls.
- Idempotency cache keyed by `(TerminalId, STAN, RRN, MTI)` with short TTL.
- Per-terminal rate limits (e.g. ≤ 6 transactions/min).
- Byte-for-byte passthrough of `isoMsg`, Modern-profile responses (`X-Profile-Signature`
  HMAC over raw bytes), and update ZIPs (no re-serialization, no re-packing). The current
  framework default (no body-mutating filters) satisfies this *by absence*, but nothing
  enforces it.

### 4. Request hardening

- Strict route/size allowlist; path-traversal rejection; per-route request body caps
  (SIP 64 KB, Portal REST 128 KB, Profiler 64 KB, Rahsam JSON 1 MB, Rahsam upload /
  archival 110 MB). No request-size or allowlist configuration exists in this module.

### 5. Logging / PCI

- Never log raw `isoMsg` hex; mask PAN, strip Track 2, redact `pinBlock`, `nationalCode`,
  `Authorization`, `X-Api-Key`, `digitalSignature`. No logging configuration or scrubbing
  filter exists.

### 6. Remote-control gRPC

- The monitoring gRPC domain (`ManagementTunnel` VNC/RDP, `StreamDeviceDesktop`) requires
  TLS/mTLS, RBAC, MFA, session TTL, and audit logging, and the `.NET` client currently uses
  plaintext unauthenticated HTTP/2. This module does not serve gRPC at all.

## Summary table

| Requirement | Status |
|---|---|
| TLS 1.2/1.3 protocol configuration | Configured (no certificate supplied) |
| HTTP/2 | Enabled |
| Server certificate / keystore | **Missing** |
| Cipher-suite hardening (Win7 Schannel) | Not configured |
| mTLS / terminal identity binding | Not implemented |
| HMAC request signing | Not implemented |
| Upstream credential injection | Not implemented (no upstreams defined) |
| Request size caps / allowlist | Not implemented |
| PCI log scrubbing | Not implemented |
| Idempotency / rate limiting | Not implemented |
| gRPC TLS + RBAC | Out of scope for this module |