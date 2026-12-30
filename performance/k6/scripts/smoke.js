// Smoke: single-user correctness check of the whole chain.
// k6 run scripts/smoke.js
import { GATEWAY_URL, ROUTE, METHOD, num, buildBody } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

export const options = {
  vus: num('K6_VUS', 1),
  iterations: num('K6_ITERATIONS', 1),
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}