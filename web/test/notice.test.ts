import assert from 'node:assert/strict';
import { test } from 'node:test';

import { getLatestSpeeds, TooManyRequests } from '../src/api.ts';
import { clock, noticeFor } from '../src/notice.ts';

const speeds = { window_start: '2026-12-23T13:00:00+09:00', window_end: '2026-12-23T13:05:00+09:00', links: [] };
const after = (minutes: number) => Date.parse(speeds.window_end) + minutes * 60_000;

test('평소에는 알릴 말이 없다', () => {
  assert.equal(noticeFor(speeds, undefined, after(1)), undefined);
  assert.equal(noticeFor(speeds, undefined, after(7)), undefined); // 다음 구간이 공개되기 직전
});

test('집계가 멈추면 언제부터 멈췄는지 알린다', () => {
  assert.match(noticeFor(speeds, undefined, after(11))!, /^13:05 뒤로 새 속도가 오지 않습니다/);
});

test('값이 아예 없거나, 불러오는 중이거나, 연결이 안 되면 서로 다르게 알린다', () => {
  assert.match(noticeFor({ window_start: null, window_end: null, links: [] }, undefined, after(0))!, /공개된 속도가 없습니다/);
  assert.match(noticeFor(undefined, undefined, after(0))!, /불러오고 있습니다/);
  assert.match(noticeFor(speeds, 'offline', after(1))!, /연결하지 못했습니다/);
  assert.match(noticeFor(speeds, 'busy', after(1))!, /요청이 몰려/);
});

test('시각은 응답에 적힌 한국 시각 그대로 보여 준다', () => {
  assert.equal(clock('2026-12-23T13:05:00+09:00'), '13:05');
});

test('429 만 요청이 몰린 것으로 본다', async (t) => {
  let status = 429;
  t.mock.method(globalThis, 'fetch', async () => new Response('{}', { status }));
  await assert.rejects(getLatestSpeeds(), TooManyRequests);
  status = 503;
  await assert.rejects(getLatestSpeeds(), (error) => !(error instanceof TooManyRequests));
});
