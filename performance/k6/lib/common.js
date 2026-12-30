// Shared request + check logic for all performance k6 scripts.
import http from 'k6/http';
import { check } from 'k6';
import { EXPECTED_STATUS, CORRELATION_HEADER, requestParams } from './config.js';

// k6 preserves response header casing as sent by the server, so header
// lookups must be case-insensitive (gateway may echo X-Correlation-ID).
function headerValue(res, name) {
  const want = name.toLowerCase();
  const key = Object.keys(res.headers).find((k) => k.toLowerCase() === want);
  return key === undefined ? undefined : res.headers[key];
}

// Perform one gateway request and run correctness checks. The correlation id
// is generated here, sent on the request, and the response must echo the
// EXACT same value (not merely contain a header) so gateway-side and
// simulator-side observations can be tied to this one request.
// Returns the response so callers can add scenario-specific assertions.
export function doRequest(url, route, body, params) {
  const cid = `k6-${__VU}-${__ITER}-${Date.now()}`;
  const reqParams = Object.assign({}, requestParams(), params || {});
  reqParams.headers[CORRELATION_HEADER] = cid;

  const res = http.request(
    (params && params.method) || 'POST',
    `${url}${route}`,
    body,
    reqParams
  );

  check(res, {
    [`status is ${EXPECTED_STATUS}`]: (r) => r.status === EXPECTED_STATUS,
    'correlation header echoed exactly': (r) => headerValue(r, CORRELATION_HEADER) === cid,
    'body is non-empty': (r) => Boolean(r.body && r.body.length > 0),
  });

  return res;
}