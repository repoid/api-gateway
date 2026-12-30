// Spike: sudden burst on top of a low baseline, then recovery.
// k6 run scripts/spike.js
import { GATEWAY_URL, ROUTE, METHOD, num, str, parseStages, buildBody, baseThresholds } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

// Default: 10s @ 10 rps -> 10s @ 500 rps (burst) -> 30s back to 10 rps (drain)
const stages = parseStages(
  'K6_SPIKE_STAGES',
  '10s:10,10s:500,30s:10,30s:0'
);

export const options = {
  scenarios: {
    spike: {
      executor: 'ramping-arrival-rate',
      stages,
      preAllocatedVUs: num('K6_PREALLOCATED_VUS', 50),
      maxVUs: num('K6_MAX_VUS', 1000),
    },
  },
  thresholds: baseThresholds(),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}