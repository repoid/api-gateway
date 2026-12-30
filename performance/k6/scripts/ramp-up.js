// Ramp-up: gradually increase concurrent users / arrival rate.
// Default uses ramping-arrival-rate (throughput-oriented) stages:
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

// k6 v2.4 validates scenario options strictly and the two executors accept
// disjoint VU fields (verified experimentally): ramping-arrival-rate takes
// preAllocatedVUs/maxVUs (maxVUs caps VUs), ramping-vus takes only startVUs
// (VU count is fully stage-driven). Passing a field from the other executor
// fails initialization with "unknown field".
const scenario = { executor, stages };
if (executor === 'ramping-vus') {
  scenario.startVUs = num('K6_START_VUS', 1);
} else {
  scenario.preAllocatedVUs = num('K6_PREALLOCATED_VUS', 50);
  scenario.maxVUs = num('K6_MAX_VUS', 500);
}

export const options = {
  scenarios: { ramp: scenario },
  thresholds: baseThresholds(),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}