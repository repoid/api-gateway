// Ramp-up: gradually increase concurrent users / arrival rate.
// Default uses constant-arrival-rate (throughput-oriented) stages:
//   30s @ 50 req/s -> 30s @ 200 req/s -> 30s @ 0 (drain)
// Override with K6_RAMP_STAGES="duration:target,..." or switch executor via
// K6_EXECUTOR=ramping-vus (target = VUs).
// k6 run scripts/ramp-up.js
import { GATEWAY_URL, ROUTE, METHOD, num, str, parseStages, buildBody, baseThresholds } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

const executor = str('K6_EXECUTOR', 'ramping-arrival-rate');
const stages = parseStages(
  'K6_RAMP_STAGES',
  executor === 'ramping-vus' ? '30s:50,30s:200,30s:0' : '30s:50,30s:200,30s:0'
);

export const options = {
  scenarios: {
    ramp: {
      executor,
      startVUs: num('K6_START_VUS', 1),
      stages,
      preAllocatedVUs: num('K6_PREALLOCATED_VUS', 50),
      maxVUs: num('K6_MAX_VUS', 500),
    },
  },
  thresholds: baseThresholds(),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}