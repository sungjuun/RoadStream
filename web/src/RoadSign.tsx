import type { LinkProperties, LinkSpeed } from './api.ts';
import { FEW_VEHICLES, LEVELS } from './levels.ts';
import { directionName } from './links.ts';
import { LineSample } from './Panel.tsx';

interface Props {
  road: LinkProperties;
  /** 진행 방향의 방위각(도). */
  bearing: number;
  speed: LinkSpeed | undefined;
  onClose: () => void;
}

/** 고른 도로의 이름과 속도. 거리의 도로명판처럼 뾰족한 쪽이 차가 가는 쪽(동 또는 서)을 가리킨다. */
export function RoadSign({ road, bearing, speed, onClose }: Props) {
  return (
    <section className="sign" aria-label="고른 도로" onKeyDown={(event) => event.key === 'Escape' && onClose()}>
      <header className={bearing > 180 ? 'plate to-west' : 'plate to-east'}>
        <h2>{road.name ?? (road.road_type === 'RAMP' ? '도시고속도로 연결로' : '이름 없는 도로')}</h2>
        <p>{directionName(bearing)}</p>
      </header>
      <div className="reading">
        {speed ? (
          <p>
            <strong>{Math.round(speed.speed_kmh)}</strong> km/h
            <span className="level">
              <LineSample look={LEVELS[speed.level]} /> {LEVELS[speed.level].label}
            </span>
            <small>
              {speed.vehicle_count < FEW_VEHICLES
                ? `차량 ${speed.vehicle_count}대로 낸 값이라 실제와 다를 수 있습니다.`
                : `차량 ${speed.vehicle_count}대의 평균`}
            </small>
          </p>
        ) : (
          <p>5분 동안 지나간 차가 없어 정보가 없습니다.</p>
        )}
        <button type="button" onClick={onClose}>닫기</button>
      </div>
    </section>
  );
}
