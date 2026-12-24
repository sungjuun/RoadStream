-- 링크별 5분 대표속도 이력. 집계(aggregator/)가 쓰고 제공 API(api/)가 읽는다. 여러 번 실행해도 결과가 같다.
--
-- link_id 에 외래 키를 걸지 않는다. 도로망을 다시 적재하면 없어진 링크가 road_link 에서 지워지는데(load_road_link.sql),
-- 외래 키가 있으면 적재가 실패하거나 그 링크의 이력까지 함께 지워진다.
CREATE TABLE IF NOT EXISTS link_speed_5m (
    link_id       text NOT NULL,
    window_start  timestamptz NOT NULL,          -- 5분 구간이 시작한 시각
    speed_kmh     double precision NOT NULL,     -- 대표속도 (0.1km/h 단위). 점이 적으면 앞 30분에서 빌려 낸 값일 수 있다 (ADR 0027)
    vehicle_count integer NOT NULL,              -- 이 구간에 지나간 차량 수
    point_count   integer NOT NULL,              -- 이 구간의 점 수. 늦은 점이 더해질수록 커진다
    updated_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (link_id, window_start)          -- 링크 하나의 기간 조회에 쓴다
);

-- 한 시각의 모든 링크를 보거나 오래된 이력을 지울 때 쓴다
CREATE INDEX IF NOT EXISTS link_speed_5m_window_idx ON link_speed_5m (window_start);
