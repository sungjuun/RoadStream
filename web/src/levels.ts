import type { Level } from './api.ts';

export interface LineLook {
  label: string;
  color: string;
  /** 원활을 1로 본 선 굵기. 막힐수록 굵게 그려, 색을 구분하기 어려운 사람도 알아볼 수 있게 한다. */
  width: number;
}

/** 지도와 범례가 함께 쓰는 등급별 모양. 세 색은 적록 색각 이상에서도 구분되는지 검사한 조합이다 (ADR 0023). */
export const LEVELS: Record<Level, LineLook> = {
  CONGESTED: { label: '정체', color: '#c81e1e', width: 1.6 },
  SLOW: { label: '서행', color: '#f2a100', width: 1.3 },
  SMOOTH: { label: '원활', color: '#12a150', width: 1 },
};

export const NO_INFO: LineLook = { label: '정보 없음', color: '#a3abb0', width: 0.6 };

/** 이보다 적은 차량으로 낸 값은 실제와 많이 다를 수 있어 흐리게 그린다 (ADR 0018). */
export const FEW_VEHICLES = 3;
export const FAINT_OPACITY = 0.45;
