import http from 'k6/http';
import { check } from 'k6';
import exec from 'k6/execution';
import { Trend } from 'k6/metrics';

const latency = new Trend('operation_latency', true);
const engineLatency = new Trend('engine_command_latency', true);
const venueLatency = new Trend('venue_latency', true);
const workload = __ENV.WORKLOAD || 'trade';
const base = __ENV.BASE_URL || 'http://investment:8091';
const rate = Number(__ENV.RATE || 100);
const warmup = Number(__ENV.WARMUP_SECONDS || 60);
const duration = Number(__ENV.DURATION_SECONDS || 120);
const internalTimings = __ENV.INTERNAL_TIMINGS === 'true';
const vus = {
  preAllocatedVUs: Number(__ENV.PREALLOCATED_VUS || 50),
  maxVUs: Number(__ENV.MAX_VUS || 50),
};
export const options = {
  scenarios: {
    workload: { executor: 'constant-arrival-rate', rate, timeUnit: '1s', duration: `${warmup + duration}s`, gracefulStop: '30s', ...vus },
  },
  summaryTrendStats: ['min', 'med', 'avg', 'p(95)', 'p(99)', 'p(99.9)', 'max'],
  thresholds: {
    http_req_failed: ['rate==0'],
    checks: ['rate==1'],
    dropped_iterations: ['count==0'],
    // Materialize measurement-only throughput separately from the warmup.
    'http_reqs{phase:measure}': ['count>0'],
    operation_latency: ['p(99)>=0'],
  },
};

export function setup() {
  const response = http.get(`${base}/actuator/health`);
  if (response.status !== 200 || response.json('status') !== 'UP') {
    throw new Error('Investment service is not healthy');
  }
}

export default function () {
  // One continuous scenario preserves warmed connections and VUs across phases.
  const measuring = (Date.now() - exec.scenario.startTime) >= warmup * 1000;
  const payload = workload === 'trade' ? { symbol: 'DDOG', side: 'BUY', quantity: 1, referencePrice: 100 } : {
    accountId: 900001,
    cpf: '00000000000',
    userName: 'Latency Lab Synthetic',
    productCode: 'CDI_100',
    amount: 100,
    requestedBy: 'latency-lab',
  };
  const path = workload === 'trade' ? '/api/trades/mock' : '/api/investments/subscribe';
  const response = http.post(`${base}${path}`, JSON.stringify(payload), { headers: { 'Content-Type': 'application/json' }, timeout: '5s', tags: { phase: measuring ? 'measure' : 'warmup' } });
  let body = null;
  try { body = response.json(); } catch (error) { /* Failed response is rejected by the checks. */ }
  const timingState = body && (internalTimings
    ? Number.isFinite(body.engineCommandLatencyMs) && Number.isFinite(body.venueLatencyMs)
    : body.engineCommandLatencyMs === null && body.venueLatencyMs === null);
  const matched = workload !== 'trade' || (body && body.engine === 'exchange-core' && body.engineVersion === '0.5.3' && body.simulated === true && body.status === 'FILLED' && body.quantity === payload.quantity && body.matchedOrderId > 0 && timingState);
  check(response, { 'operation completed': (r) => r.status === 201 && matched });
  if (measuring) {
    const tags = { request_id: `${__VU}-${__ITER}`, status: String(response.status), matched: String(Boolean(matched)) };
    latency.add(response.timings.duration, tags);
    if (internalTimings && response.status === 201 && matched && workload === 'trade') {
      engineLatency.add(body.engineCommandLatencyMs, tags);
      venueLatency.add(body.venueLatencyMs, tags);
    }
  }
}

export function handleSummary(data) {
  const report = {
    mode: __ENV.STUDY_MODE || 'unspecified',
    recorded_at: new Date().toISOString(),
    workload: { kind: workload, base, rate, warmup_seconds: warmup, measurement_seconds: duration, ...vus },
    // This excludes connection establishment; keep http_req_blocked/connecting too.
    latency_unit: 'ms',
    measurement_requests: data.metrics['http_reqs{phase:measure}'],
    ...data,
  };
  const json = JSON.stringify(report, null, 2);
  return { stdout: `${json}\n`, [`${__ENV.RESULTS_DIR || '/results'}/${__ENV.RUN_ID || 'summary'}.json`]: json };
}
