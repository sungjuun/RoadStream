-- links.geojson 을 road_link 에 넣는다. 파일이 항상 정답이다: 새 링크는 추가, 바뀐 링크는 수정, 파일에 없는 링크는 삭제.
-- 전체가 트랜잭션 하나라서 중간에 실패하면 이전 도로망이 그대로 남는다.
-- 실행: NETWORK_FILE=links.geojson psql -v ON_ERROR_STOP=1 -f road_link.sql -f load_road_link.sql
\set content `cat "$NETWORK_FILE"`

BEGIN;

CREATE TEMP TABLE new_link ON COMMIT DROP AS
SELECT p ->> 'link_id'                          AS link_id,
       (p ->> 'u')::bigint                      AS from_node,
       (p ->> 'v')::bigint                      AS to_node,
       p ->> 'highway'                          AS highway,
       p ->> 'name'                             AS name,
       (p ->> 'length_m')::double precision     AS length_m,
       (p ->> 'speed_limit_kmh')::double precision AS speed_limit_kmh,
       ST_SetSRID(ST_GeomFromGeoJSON(g), 4326)  AS geom
FROM (SELECT f -> 'properties' AS p, f -> 'geometry' AS g
      FROM jsonb_array_elements((:'content')::jsonb -> 'features') AS f) AS feature;

-- 빈 파일로 도로망을 통째로 지우는 사고를 막는다
DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM new_link) THEN
        RAISE EXCEPTION 'links.geojson 에 링크가 하나도 없다. 적재를 중단한다';
    END IF;
END $$;

DELETE FROM road_link AS old
WHERE NOT EXISTS (SELECT 1 FROM new_link WHERE new_link.link_id = old.link_id);

INSERT INTO road_link AS old (link_id, from_node, to_node, highway, name, length_m, speed_limit_kmh, geom)
SELECT link_id, from_node, to_node, highway, name, length_m, speed_limit_kmh, geom
FROM new_link
ON CONFLICT (link_id) DO UPDATE
SET from_node       = excluded.from_node,
    to_node         = excluded.to_node,
    highway         = excluded.highway,
    name            = excluded.name,
    length_m        = excluded.length_m,
    speed_limit_kmh = excluded.speed_limit_kmh,
    geom            = excluded.geom;

COMMIT;

SELECT count(*)                                AS links,
       round(sum(length_m)::numeric / 1000, 1) AS total_km
FROM road_link;
