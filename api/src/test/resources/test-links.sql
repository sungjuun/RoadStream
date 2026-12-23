-- 통합 테스트용 도로망. 이름과 등급만 실제와 같고 모양은 아무 값이다.
INSERT INTO road_link (link_id, from_node, to_node, highway, name, length_m, speed_limit_kmh, geom)
VALUES ('EXPRESSWAY', 1, 2, 'trunk', '강변북로', 512.34, 80, ST_GeomFromText('LINESTRING(126.9012345 37.5512345, 126.91 37.56)', 4326)),
       ('ARTERIAL', 2, 3, 'secondary', '월드컵로', 100, 50, ST_GeomFromText('LINESTRING(126.91 37.56, 126.92 37.56)', 4326)),
       ('NO-NAME', 3, 4, 'trunk_link', NULL, 80, 50, ST_GeomFromText('LINESTRING(126.92 37.56, 126.93 37.57)', 4326));

-- 응답이 압축될 만큼(2KB 이상) 채운다
INSERT INTO road_link (link_id, from_node, to_node, highway, name, length_m, speed_limit_kmh, geom)
SELECT 'FILL-' || n, n, n + 1, 'tertiary', '채움로', 100, 50, ST_GeomFromText('LINESTRING(126.91 37.56, 126.92 37.56)', 4326)
FROM generate_series(1, 20) AS n;
