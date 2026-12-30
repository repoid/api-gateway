// Stress: push past the expected capacity until failure behaviour is visible.
// OWNER AUTHORIZATION REQUIRED before running (see README "Stress profiles").
// k6 run scripts/stress.js   (K6_STRESS_STAGES, K6_MAX_VUS configurable)
import { GATEWAY_URL, ROUTE, METHOD, num, str, parseStages, buildBody } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

// Default: 30s @ 200 -> +200 every 30s up to 1000 rps -> 30s drain.
// Calibrate against simulator/gateway limits BEFORE raising these.
const stages = parseStages(
  'K6_STRESS_STAGES',
  '30s:200,30s:400,30s:600,30s:800,30s:1000,30s:0'
);

export const options = {
  scenarios: {
    stress: {
      executor: 'ramping-arrival-rate',
      stages,
      preAllocatedVUs: num('K6_PREALLOCATED_VUS', 100),
      maxVUs: num('K6_MAX_VUS', 2000),
    },
  },
  // Stress runs are intentionally threshold-free: the point is to OBSERVE the
  // breaking point (pool exhaustion, 5xx rates, p99 blowup) via Prometheus.
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}