-- 도로 링크 표. 도로망의 공용 기준이다: 맵매칭이 시작할 때 읽고, 4주차부터 집계(길이·제한속도)와 지도(형상)가 같이 쓴다.
-- 여러 번 실행해도 결과가 같다.
CREATE EXTENSION IF NOT EXISTS postgis;

CREATE TABLE IF NOT EXISTS road_link (
    link_id         text PRIMARY KEY,                   -- "{출발 노드}-{도착 노드}-{번호}" (ADR 0001)
    from_node       bigint NOT NULL,                    -- OSM 노드 ID. 링크는 from_node → to_node 방향으로만 달린다
    to_node         bigint NOT NULL,
    highway         text NOT NULL,                      -- OSM 도로 등급
    name            text,                               -- 도로 이름. OSM 에 없으면 NULL
    length_m        double precision NOT NULL CHECK (length_m > 0),
    speed_limit_kmh double precision NOT NULL CHECK (speed_limit_kmh > 0),
    geom            geometry(LineString, 4326) NOT NULL -- 진행 방향 순서의 좌표 (WGS84)
);

CREATE INDEX IF NOT EXISTS road_link_geom_idx ON road_link USING gist (geom);
