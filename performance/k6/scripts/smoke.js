// Smoke: single-user correctness check of the whole chain.
// k6 run scripts/smoke.js
import { GATEWAY_URL, ROUTE, METHOD, buildBody } from '../lib/config.js';
import { doRequest } from '../lib/common.js';

export const options = {
  vus: 1,
  iterations: 1,
};

export default function () {
  doRequest(GATEWAY_URL, ROUTE, buildBody(), { method: METHOD });
}