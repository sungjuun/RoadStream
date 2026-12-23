import type { ExpressionSpecification, LayerSpecification, StyleSpecification } from 'maplibre-gl';

import type { Links } from './api.ts';
import { FAINT_OPACITY, LEVELS, NO_INFO, type LineLook } from './levels.ts';
import { overlappingLinks } from './links.ts';

export const LINKS = 'links';
/** 도로를 눌렀는지 알아보는 투명한 선. 보이는 선은 가늘어 누르기 어렵다. */
export const HIT_AREA = 'link-hit-area';
/** 고른 도로에만 그리는 층. */
export const SELECTED_LAYERS = ['link-selected', 'link-direction'];

export const PLATE_BLUE = '#0b4ea2';

/** 배경지도의 글자 아래에 도로 링크를 끼워 넣는다. */
export function buildStyle(basemap: StyleSpecification, links: Links): StyleSpecification {
  const overlapping = overlappingLinks(links);
  const features = links.features.map((link) => ({
    ...link,
    properties: { ...link.properties, overlaps: overlapping.has(link.properties.link_id) },
  }));
  const firstLabel = basemap.layers.findIndex((layer) => layer.type === 'symbol');
  const below = firstLabel < 0 ? basemap.layers.length : firstLabel;
  return {
    ...basemap,
    sources: {
      ...basemap.sources,
      [LINKS]: {
        type: 'geojson',
        data: { type: 'FeatureCollection', features },
        promoteId: 'link_id',
        attribution: '도로 링크 © <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> 기여자',
      },
    },
    layers: [...basemap.layers.slice(0, below), ...linkLayers(), ...basemap.layers.slice(below)],
  };
}

/** 확대 단계마다 원활한 도로의 선 굵기(px). */
const LINE_PX: [zoom: number, px: number][] = [[11, 1.6], [13, 3], [15, 5], [17, 9]];

type Value = number | string | ExpressionSpecification;

function byZoom(value: (px: number) => Value): ExpressionSpecification {
  return ['interpolate', ['linear'], ['zoom'], ...LINE_PX.flatMap(([zoom, px]) => [zoom, value(px)])] as ExpressionSpecification;
}

/** 등급은 속도를 받을 때마다 feature-state 로 바꿔 끼운다. 좌표를 다시 넣지 않아도 색만 바뀐다. */
function byLevel(value: (look: LineLook) => Value): ExpressionSpecification {
  const cases = Object.entries(LEVELS).flatMap(([level, look]) => [level, value(look)]);
  return ['match', ['to-string', ['feature-state', 'level']], ...cases, value(NO_INFO)] as ExpressionSpecification;
}

const width = (extra: number) => byZoom((px) => byLevel((look) => look.width * px + extra));

/**
 * 모양이 겹치는 두 방향은 저마다 진행 방향의 오른쪽으로 선 굵기의 절반만큼 비켜 그린다.
 * 우측통행이라 실제 차로의 위치와도 맞는다. (line-offset 은 양수가 진행 방향의 오른쪽이다)
 */
const offset = byZoom((px) => ['case', ['get', 'overlaps'], byLevel((look) => (look.width * px + 1) / 2), 0]);

function linkLayers(): LayerSpecification[] {
  const round = { 'line-cap': 'round', 'line-join': 'round' } as const;
  const nothing: ExpressionSpecification = ['==', ['get', 'link_id'], ''];
  return [
    { id: 'link-edge', type: 'line', source: LINKS, layout: round, paint: { 'line-color': '#fff', 'line-width': width(2), 'line-offset': offset } },
    { id: 'link-selected', type: 'line', source: LINKS, filter: nothing, layout: round,
      paint: { 'line-color': PLATE_BLUE, 'line-width': width(7), 'line-offset': offset } },
    { id: 'link-level', type: 'line', source: LINKS, layout: round,
      paint: {
        'line-color': byLevel((look) => look.color),
        'line-opacity': ['case', ['boolean', ['feature-state', 'faint'], false], FAINT_OPACITY, 1],
        'line-width': width(0),
        'line-offset': offset,
      } },
    { id: 'link-direction', type: 'symbol', source: LINKS, filter: nothing,
      layout: {
        'symbol-placement': 'line-center',
        'icon-image': 'direction',
        'icon-keep-upright': false, // 항상 진행 방향을 가리킨다
        'icon-allow-overlap': true,
        'icon-ignore-placement': true,
        'icon-offset': byZoom((px) => ['case', ['get', 'overlaps'], ['literal', [0, (LEVELS.SLOW.width * px + 1) / 2]], ['literal', [0, 0]]]),
      } },
    // 겹치는 두 방향은 누르는 자리도 양쪽으로 나눈다
    { id: HIT_AREA, type: 'line', source: LINKS,
      paint: { 'line-opacity': 0, 'line-width': 14, 'line-offset': ['case', ['get', 'overlaps'], 7, 0] } },
  ];
}
