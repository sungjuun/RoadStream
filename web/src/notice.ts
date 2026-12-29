import type { LatestSpeeds } from './api.ts';

/** 마지막 새로고침이 실패한 이유. busy 는 요청이 몰려 막힌 것이다. */
export type Failure = 'offline' | 'busy';

/** 평소에는 구간이 끝나고 늦어도 7분 안에 다음 구간이 온다 (5분 + 공개 70초 + 새로고침 30초). */
const STALE_AFTER_MS = 10 * 60_000;

/** "13:05" 처럼 응답에 적힌 한국 시각을 그대로 쓴다. 보는 사람의 시간대로 바꾸지 않는다. */
export function clock(time: string): string {
  return time.slice(11, 16);
}

/** 지도에 색이 없거나 믿기 어려울 때, 이유를 알려 주는 말. 평소에는 없다. */
export function noticeFor(speeds: LatestSpeeds | undefined, failure: Failure | undefined, now: number): string | undefined {
  if (failure === 'busy') {
    return '요청이 몰려 잠시 새 속도를 받지 못했습니다. 30초마다 다시 시도합니다.';
  }
  if (failure === 'offline') {
    return '서버에 연결하지 못했습니다. 30초마다 다시 시도합니다.';
  }
  if (!speeds) {
    return '도로 정보를 불러오고 있습니다.';
  }
  if (!speeds.window_end) {
    return '최근 1시간 동안 공개된 속도가 없습니다. 차량 위치가 들어오기 시작하면 6분쯤 뒤에 색이 나타납니다.';
  }
  if (now - Date.parse(speeds.window_end) > STALE_AFTER_MS) {
    return `${clock(speeds.window_end)} 뒤로 새 속도가 오지 않습니다. 지금 상황과 다를 수 있습니다.`;
  }
  return undefined;
}
