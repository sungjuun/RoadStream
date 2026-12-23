import type { LineString, Position } from 'geojson';

import type { Links } from './api.ts';

/**
 * 반대 방향 링크와 모양이 똑같은 링크의 ID.
 * 왕복 도로의 상당수는 OSM 에 선 하나로 그려져 있어, 두 방향의 링크가 정확히 겹친다. 그대로 그리면 한쪽 색만 보인다.
 */
export function overlappingLinks(links: Links): Set<string> {
  const shapes = new Set(links.features.map((link) => JSON.stringify(link.geometry.coordinates)));
  return new Set(
    links.features
      .filter((link) => shapes.has(JSON.stringify(link.geometry.coordinates.toReversed())))
      .map((link) => link.properties.link_id),
  );
}

/** 링크의 시작점에서 끝점을 보는 방위각(도). 북쪽이 0 이고 시계 방향이다. */
export function bearing(line: LineString): number {
  const [lon1, lat1] = line.coordinates[0] as Position as [number, number];
  const [lon2, lat2] = line.coordinates.at(-1) as Position as [number, number];
  const east = (lon2 - lon1) * Math.cos((lat1 * Math.PI) / 180); // 경도 1도는 위도 1도보다 짧다
  return (Math.atan2(east, lat2 - lat1) * 180) / Math.PI + (east < 0 ? 360 : 0);
}

const DIRECTIONS = ['북', '북동', '동', '남동', '남', '남서', '서', '북서'];

export function directionName(degrees: number): string {
  return `${DIRECTIONS[Math.round(degrees / 45) % 8]}쪽 방향`;
}

export function boundsOf(links: Links): [number, number, number, number] {
  const points = links.features.flatMap((link) => link.geometry.coordinates);
  const lon = points.map((p) => p[0]!);
  const lat = points.map((p) => p[1]!);
  return [Math.min(...lon), Math.min(...lat), Math.max(...lon), Math.max(...lat)];
}
