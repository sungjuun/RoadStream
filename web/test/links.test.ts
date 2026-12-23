import assert from 'node:assert/strict';
import { test } from 'node:test';

import type { Links } from '../src/api.ts';
import { bearing, boundsOf, directionName, overlappingLinks } from '../src/links.ts';

const link = (link_id: string, ...coordinates: [number, number][]): Links['features'][number] => ({
  type: 'Feature',
  geometry: { type: 'LineString', coordinates },
  properties: { link_id, name: null, road_type: 'ARTERIAL' },
});
const links = (...features: Links['features']): Links => ({ type: 'FeatureCollection', features });

test('모양이 겹치는 반대 방향 링크만 찾는다', () => {
  const found = overlappingLinks(
    links(
      link('가는 길', [126.9, 37.55], [126.91, 37.56], [126.92, 37.56]),
      link('오는 길', [126.92, 37.56], [126.91, 37.56], [126.9, 37.55]),
      link('양 끝만 같은 길', [126.92, 37.56], [126.9, 37.55]),
      link('일방통행', [126.93, 37.55], [126.94, 37.55]),
    ),
  );
  assert.deepEqual([...found], ['가는 길', '오는 길']);
});

test('진행 방향을 여덟 방위로 말한다', () => {
  const direction = (lon: number, lat: number) => directionName(bearing(link('', [126.9, 37.55], [126.9 + lon, 37.55 + lat]).geometry));
  assert.equal(direction(0, 0.01), '북쪽 방향');
  assert.equal(direction(0.01, 0.01), '북동쪽 방향');
  assert.equal(direction(0.01, 0), '동쪽 방향');
  assert.equal(direction(0, -0.01), '남쪽 방향');
  assert.equal(direction(-0.01, 0), '서쪽 방향');
  assert.equal(direction(-0.0001, 0.01), '북쪽 방향'); // 359도. 360도로 반올림돼도 북쪽이다
  // 서울에서 경도 0.01도는 880m, 위도 0.004도는 440m 라 동쪽에서 27도 위를 본다. 거리로 고치지 않으면 22도로 동쪽이 된다
  assert.equal(direction(0.01, 0.004), '북동쪽 방향');
});

test('모든 링크가 들어오는 범위를 구한다', () => {
  assert.deepEqual(boundsOf(links(link('a', [126.9, 37.56], [126.91, 37.55]), link('b', [126.88, 37.57], [126.89, 37.57]))), [126.88, 37.55, 126.91, 37.57]);
});
