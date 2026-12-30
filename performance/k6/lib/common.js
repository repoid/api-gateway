// Shared request + check logic for all performance k6 scripts.
import http from 'k6/http';
import { check } from 'k6';
import { EXPECTED_STATUS, CORRELATION_HEADER, requestParams } from './config.js';

// Perform one gateway request and run correctness checks.
// Returns the response so callers can add scenario-specific assertions.
export function doRequest(url, route, body, params) {
  const res = http.request(
    (params && params.method) || 'POST',
    `${url}${route}`,
    body,
    Object.assign({}, requestParams(), params || {})
  );

  // k6 preserves response header casing as sent, so match case-insensitively.
  const headerHas = (r, name) => {
    const want = name.toLowerCase();
    return Object.keys(r.headers).some((k) => k.toLowerCase() === want);
  };

  check(res, {
    [`status is ${EXPECTED_STATUS}`]: (r) => r.status === EXPECTED_STATUS,
    'correlation header echoed': (r) => headerHas(r, CORRELATION_HEADER),
    'body is non-empty': (r) => Boolean(r.body && r.body.length > 0),
  });

  return res;
}