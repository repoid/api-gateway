// Sustained: constant arrival rate for an extended period (stability / soak).
// k6 run scripts/sustained.js   (K6_RATE, K6_DURATION, K6_VUS configurable)
import { GATEWAY_URL, ROUTE, METHOD, num, str, buildBody, baseThresholds } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

export const options = {
  scenarios: {
    sustained: {
      executor: 'constant-arrival-rate',
      rate: num('K6_RATE', 50),
      timeUnit: '1s',
      duration: str('K6_DURATION', '5m'),
      preAllocatedVUs: num('K6_PREALLOCATED_VUS', 50),
      maxVUs: num('K6_MAX_VUS', 500),
    },
  },
  thresholds: baseThresholds(),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}