// 수집 API 부하 측정 (k6). 실행 방법은 collector/README.md 의 "부하 측정" 참고.
//
// 단계마다 정해진 속도로 요청을 보낸다(open model). 응답을 받아야 다음 요청을 보내는 방식(closed model)이면
// 서버가 느려질 때 보내는 속도도 함께 느려져, 밀린 요청이 겪었을 지연이 결과에서 빠진다(coordinated omission).
import http from 'k6/http';
import { Counter } from 'k6/metrics';

const URL = __ENV.URL || 'http://collector:8080/api/v1/gps';
const BATCH = Number(__ENV.BATCH || 100); // 요청당 레코드 수. 차량 100대가 1초에 한 번씩 보내는 양
const RATES = (__ENV.RATES || '50,500,1000,1500,2000,2500,3000').split(',').map(Number); // 단계별 초당 요청 수
const STEP_S = Number(__ENV.STEP_S || 7);
const WARMUP_S = Number(__ENV.WARMUP_S || 15); // JVM 이 코드를 최적화할 때까지 먼저 돌리고, 결과에서는 뺀다
const GAP_S = 3; // 앞 단계에서 밀린 요청이 다음 단계에 섞이지 않게 쉰다
const VUS = Number(__ENV.VUS || 300); // 동시에 응답을 기다릴 수 있는 요청 수

const accepted = new Counter('accepted');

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

if (WARMUP_S > 0) addStep('warmup', Math.min(100, Math.max(...RATES)), WARMUP_S);
const steps = RATES.map((rate, i) => ({ name: `step${i + 1}`, rate }));
for (const { name, rate } of steps) {
  addStep(name, rate, STEP_S);
  for (const metric of ['http_reqs', 'dropped_iterations', 'accepted']) {
    thresholds[`${metric}{scenario:${name}}`] = ['count>=0'];
  }
  thresholds[`http_req_failed{scenario:${name}}`] = ['rate>=0'];
  thresholds[`http_req_duration{scenario:${name}}`] = ['max>=0'];
}

export const options = {
  scenarios,
  thresholds,
  summaryTrendStats: ['med', 'p(95)', 'p(99)', 'max'],
};

const params = {
  headers: { 'Content-Type': 'application/json', 'X-Api-Key': __ENV.COLLECTOR_API_KEY || '' },
  timeout: '30s',
};

// 본문은 가상 사용자마다 한 번만 만들고 요청마다 시각만 바꾼다. 부하 발생기가 CPU 를 덜 쓰게 하기 위해서다.
let template;
function body() {
  if (!template) {
    template = JSON.stringify(Array.from({ length: BATCH }, (_, i) => ({
      vehicle_id: `LT-${__VU}-${i}`,
      ts: '@',
      lat: Number((37.53 + Math.random() * 0.06).toFixed(6)), // 마포구 부근
      lon: Number((126.87 + Math.random() * 0.09).toFixed(6)),
      speed_kmh: Number((Math.random() * 80).toFixed(1)),
      heading_deg: Number((Math.random() * 360).toFixed(1)),
    })));
  }
  return template.split('@').join(new Date().toISOString());
}

export default function () {
  const res = http.post(URL, body(), params);
  if (res.status === 202) accepted.add(res.json('accepted'));
}

export function handleSummary(data) {
  const value = (metric, step, stat) => data.metrics[`${metric}{scenario:${step}}`]?.values[stat] ?? 0;
  const ms = (x) => (x >= 1000 ? `${(x / 1000).toFixed(1)}s` : `${x.toFixed(1)}ms`);
  const rows = steps.map(({ name, rate }) => {
    const duration = (stat) => ms(value('http_req_duration', name, stat));
    return `| ${rate} | ${rate * BATCH} | ${Math.round(value('accepted', name, 'count') / STEP_S)} `
      + `| ${duration('med')} | ${duration('p(95)')} | ${duration('p(99)')} | ${duration('max')} `
      + `| ${(value('http_req_failed', name, 'rate') * 100).toFixed(1)}% | ${value('dropped_iterations', name, 'count')} |`;
  });
  const total = data.metrics.accepted ? data.metrics.accepted.values.count : 0;
  return {
    stdout: [
      `요청당 ${BATCH}건, 단계당 ${STEP_S}초`,
      '| 초당 요청 | 보낸 레코드/초 | 저장된 레코드/초 | p50 | p95 | p99 | 최대 | 실패 | 못 보낸 요청 |',
      '|---|---|---|---|---|---|---|---|---|',
      ...rows,
      `수락된 레코드 합계(준비 운전 포함): ${total}`,
      '',
    ].join('\n'),
  };
}
