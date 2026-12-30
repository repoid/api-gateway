// Baseline: steady low load to capture reference latency/throughput.
// k6 run scripts/baseline.js
import { GATEWAY_URL, ROUTE, METHOD, num, str, buildBody, baseThresholds } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

export const options = {
  vus: num('K6_VUS', 2),
  duration: str('K6_DURATION', '1m'),
  thresholds: baseThresholds(),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}