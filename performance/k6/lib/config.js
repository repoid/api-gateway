// Shared configuration for all performance k6 scripts.
// Every value is overridable via environment variables (see .env.example and
// README "k6 scenarios"). Defaults are deliberately conservative: this is a
// test environment, and load levels must be calibrated (README Phase 2).

export const GATEWAY_URL = __ENV.K6_URL || 'https://localhost:8443';
export const ROUTE = __ENV.K6_ROUTE || '/webatm/post-service';
export const METHOD = (__ENV.K6_METHOD || 'POST').toUpperCase();
export const EXPECTED_STATUS = Number(__ENV.K6_EXPECTED_STATUS || '200');
export const PAYLOAD_BYTES = Number(__ENV.K6_PAYLOAD_BYTES || '256');

// Test-only TLS handling: the gateway uses the image's bundled self-signed
// TEST keystore. Scoped to these scripts; never reuse elsewhere.
export const INSECURE_SKIP_TLS_VERIFY =
  (__ENV.K6_INSECURE_SKIP_TLS_VERIFY || 'true') === 'true';

export const CORRELATION_HEADER = 'X-Correlation-ID';

export function num(name, def) {
  const v = __ENV[name];
  if (v === undefined || v === '') return def;
  const n = Number(v);
  if (Number.isNaN(n)) throw new Error(`${name}=${v} is not a number`);
  return n;
}

export function str(name, def) {
  const v = __ENV[name];
  return v === undefined || v === '' ? def : v;
}

// Request params shared by all scripts, including a unique correlation id so
// gateway-side and simulator-side observations can be tied to one request.
export function requestParams() {
  return {
    headers: {
      'Content-Type': 'application/json',
      [CORRELATION_HEADER]: `k6-${__VU}-${__ITER}-${Date.now()}`,
    },
    timeout: str('K6_REQUEST_TIMEOUT', '60s'),
    insecureSkipTLSVerify: INSECURE_SKIP_TLS_VERIFY,
  };
}

// JSON body padded to roughly PAYLOAD_BYTES (the simulator returns a matching
// payload; request size mainly matters for upload-shaped scenarios).
export function buildBody() {
  const base = { terminalId: 'PERF-0001', txnType: 'BALANCE' };
  let json = JSON.stringify(base);
  const pad = PAYLOAD_BYTES - json.length;
  if (pad > 0) {
    json = JSON.stringify({ ...base, payload: 'A'.repeat(pad) });
  }
  return json;
}

// Thresholds are configurable so a run can be "measure-only" (no thresholds)
// or gated (fail the run when SLOs break). p95=0 / unset disables.
export function baseThresholds() {
  const t = {};
  const p95 = num('K6_THRESHOLD_P95_MS', 0);
  if (p95 > 0) {
    t['http_req_duration'] = [`p(95)<${p95}`];
  }
  const failRate = __ENV.K6_THRESHOLD_FAIL_RATE;
  if (failRate !== undefined && failRate !== '') {
    t['http_req_failed'] = [`rate<${failRate}`];
  }
  return t;
}

// Parse "30s:10,60s:50,30s:0" stage lists (duration:target) for
// ramping-vus / ramping-arrival-rate executors.
export function parseStages(spec, def) {
  const raw = str(spec, def);
  return raw.split(',').map((part) => {
    const [duration, target] = part.trim().split(':');
    if (!duration || target === undefined) {
      throw new Error(`invalid stage "${part}" in ${spec}; want duration:target`);
    }
    return { duration: duration.trim(), target: Number(target.trim()) };
  });
}