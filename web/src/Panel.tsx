import type { LatestSpeeds, Level } from './api.ts';
import { FAINT_OPACITY, LEVELS, NO_INFO, type LineLook } from './levels.ts';
import { clock, noticeFor, type Failure } from './notice.ts';

interface Props {
  linkCount: number;
  speeds: LatestSpeeds | undefined;
  failure: Failure | undefined;
}

/** 지도의 기준 시각과 범례. */
export function Panel({ linkCount, speeds, failure }: Props) {
  const notice = noticeFor(speeds, failure, Date.now());
  const count = (level: Level) => speeds?.links.filter((link) => link.level === level).length ?? 0;
  return (
    <aside className="panel">
      <h1>마포구 소통 상황</h1>
      {speeds?.window_start && speeds.window_end && (
        <p className="basis">
          <strong>{clock(speeds.window_end)}</strong> 기준
          <span>{clock(speeds.window_start)}부터 5분 동안의 평균속도</span>
        </p>
      )}
      {notice && <p className="notice" role="status">{notice}</p>}
      <ul className="legend">
        {(Object.keys(LEVELS) as Level[]).map((level) => (
          <LegendRow key={level} look={LEVELS[level]} count={count(level)} />
        ))}
        <LegendRow look={NO_INFO} count={linkCount - (speeds?.links.length ?? 0)} />
      </ul>
      <p className="hint">
        <LineSample look={LEVELS.SMOOTH} opacity={FAINT_OPACITY} /> 흐린 선은 차량 1~2대로 낸 값이라 실제와 다를 수 있습니다.
      </p>
      <p className="hint">가상 차량의 GPS로 계산한 값입니다. 실제 교통 상황이 아닙니다.</p>
    </aside>
  );
}

function LegendRow({ look, count }: { look: LineLook; count: number }) {
  return (
    <li>
      <LineSample look={look} />
      <span className="level">{look.label}</span>
      <span className="count">{count.toLocaleString('ko')}곳</span>
    </li>
  );
}

/** 지도에 그린 것과 같은 색과 굵기의 선 토막. */
export function LineSample({ look, opacity = 1 }: { look: LineLook; opacity?: number }) {
  return <i className="line" style={{ height: look.width * 5, background: look.color, opacity }} aria-hidden />;
}
