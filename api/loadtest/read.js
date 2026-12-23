// 제공 API 부하 측정 (k6). 실행 방법은 api/README.md 의 "부하 측정" 참고.
//
// 단계마다 정해진 속도로 요청을 보낸다(open model). 이유는 collector/loadtest/ingest.js 와 ADR 0012 에 있다.
import http from 'k6/http';

const URL = __ENV.URL || 'http://api:8084/api/v1/speeds/latest';
const RATES = (__ENV.RATES || '1000,2000,5000,10000,15000,20000,25000,30000').split(',').map(Number); // 단계별 초당 요청 수
const STEP_S = Number(__ENV.STEP_S || 7);
const WARMUP_S = Number(__ENV.WARMUP_S || 15); // JVM 이 코드를 최적화할 때까지 먼저 돌리고, 결과에서는 뺀다
const GAP_S = 3; // 앞 단계에서 밀린 요청이 다음 단계에 섞이지 않게 쉰다
const VUS = Number(__ENV.VUS || 400); // 동시에 응답을 기다릴 수 있는 요청 수
const CHECK = __ENV.CHECK === '1'; // 1 이면 전에 받은 것과 같은지만 묻는다 (If-None-Match)

const scenarios = {};
const thresholds = {}; // k6 는 임곗값이 걸린 태그만 단계별로 집계해 주므로, 항상 통과하는 값을 건다
let startS = 0;

function addStep(name, rate, durationS) {
  scenarios[name] = {
    executor: 'constant-arrival-rate',
    rate,
    timeUnit: '1s',
    startTime: `${startS}s`,
    duration: `${durationS}s`,
    gracefulStop: `${GAP_S}s`,
    preAllocatedVUs: VUS,
  };
  startS += durationS + GAP_S;
}

if (WARMUP_S > 0) addStep('warmup', Math.min(300, Math.max(...RATES)), WARMUP_S);
const steps = RATES.map((rate, i) => ({ name: `step${i + 1}`, rate }));
for (const { name, rate } of steps) {
  addStep(name, rate, STEP_S);
  for (const metric of ['http_reqs', 'dropped_iterations', 'data_received']) {
    thresholds[`${metric}{scenario:${name}}`] = ['count>=0'];
  }
  thresholds[`http_req_failed{scenario:${name}}`] = ['rate>=0'];
  thresholds[`http_req_duration{scenario:${name}}`] = ['max>=0'];
}

export const options = {
  scenarios,
  thresholds,
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
  discardResponseBodies: true, // 부하 발생기가 압축을 풀거나 본문을 들고 있느라 느려지지 않게 한다
};

const headers = { 'Accept-Encoding': 'gzip' }; // 브라우저처럼 압축된 응답을 받는다

export function setup() {
  return { etag: CHECK ? http.get(URL, { headers }).headers.Etag : undefined };
}

export default function ({ etag }) {
  http.get(URL, { headers: etag ? { ...headers, 'If-None-Match': etag } : headers, timeout: '30s' });
}

export function handleSummary(data) {
  const value = (metric, step, stat) => data.metrics[`${metric}{scenario:${step}}`]?.values[stat] ?? 0;
  const ms = (x) => (x >= 1000 ? `${(x / 1000).toFixed(1)}s` : `${x.toFixed(1)}ms`);
  const rows = steps.map(({ name, rate }) => {
    const duration = (stat) => ms(value('http_req_duration', name, stat));
    const answered = value('http_reqs', name, 'count');
    return `| ${rate} | ${Math.round(answered / STEP_S)} `
      + `| ${duration('med')} | ${duration('p(95)')} | ${duration('p(99)')} | ${duration('max')} `
      + `| ${(value('http_req_failed', name, 'rate') * 100).toFixed(1)}% | ${value('dropped_iterations', name, 'count')} `
      + `| ${(value('data_received', name, 'count') / answered / 1000).toFixed(1)}KB |`;
  });
  return {
    stdout: [
      `${URL}${CHECK ? ' (If-None-Match)' : ''}, 단계당 ${STEP_S}초`,
      '| 초당 요청 | 초당 응답 | p50 | p95 | p99 | 최대 | 실패 | 못 보낸 요청 | 응답 크기 |',
      '|---|---|---|---|---|---|---|---|---|',
      ...rows,
      '',
    ].join('\n'),
  };
}
