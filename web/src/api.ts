import type { FeatureCollection, LineString } from 'geojson';

/** 제공 API 의 응답 (docs/api/traffic.md). */

export type Level = 'CONGESTED' | 'SLOW' | 'SMOOTH';

export interface LinkProperties {
  link_id: string;
  name: string | null;
  road_type: 'EXPRESSWAY' | 'RAMP' | 'ARTERIAL';
}

export type Links = FeatureCollection<LineString, LinkProperties>;

export interface LinkSpeed {
  link_id: string;
  speed_kmh: number;
  level: Level;
  vehicle_count: number;
}

export interface LatestSpeeds {
  window_start: string | null;
  window_end: string | null;
  /** 값이 있는 링크만. 여기 없는 링크는 "정보 없음"이다. */
  links: LinkSpeed[];
}

async function get<T>(path: string): Promise<T> {
  const response = await fetch(path, { signal: AbortSignal.timeout(10_000) });
  if (!response.ok) {
    throw new Error(`${path} 응답 ${response.status}`);
  }
  return response.json();
}

export const getLinks = () => get<Links>('/api/v1/links');
export const getLatestSpeeds = () => get<LatestSpeeds>('/api/v1/speeds/latest');
