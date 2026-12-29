-- 링크별 5분 대표속도 이력. 집계(aggregator/)가 쓰고 제공 API(api/)가 읽는다. 여러 번 실행해도 결과가 같다.
--
-- 겉으로는 표 하나지만 속은 달마다 표가 따로 있다(파티셔닝): link_speed_5m_202612, link_speed_5m_202701, ...
-- 오래된 달은 행을 하나씩 지우지 않고 그 달의 표를 통째로 버린다. 달은 한국 시각으로 나눈다 (ADR 0034).
--
-- link_id 에 외래 키를 걸지 않는다. 도로망을 다시 적재하면 없어진 링크가 road_link 에서 지워지는데(load_road_link.sql),
-- 외래 키가 있으면 적재가 실패하거나 그 링크의 이력까지 함께 지워진다.

-- ── 달마다의 표를 다루는 함수. 이 파일, 집계, 테스트가 함께 쓴다 ──────────────────────────────────────

-- 이 시각이 든 달의 표가 없으면 만든다. 새로 만들었으면 true.
-- 바로 PARTITION OF 로 만들지 않고 따로 만들어 붙인다(ATTACH). PARTITION OF 는 표 전체를 잠가서, 오래 걸리는 조회가
-- 하나 있으면 그 뒤에 온 조회까지 모두 기다리게 한다.
CREATE OR REPLACE FUNCTION ensure_link_speed_month(at timestamptz) RETURNS boolean
LANGUAGE plpgsql AS $$
DECLARE
    month timestamp := date_trunc('month', at AT TIME ZONE 'Asia/Seoul');
    part  text := 'link_speed_5m_' || to_char(month, 'YYYYMM');
BEGIN
    -- 여럿이 같은 달을 함께 만들면 IF NOT EXISTS 로도 오류가 난다. 한 줄로 세우고, 차례가 온 뒤에 있는지 본다
    PERFORM pg_advisory_xact_lock(hashtext('link_speed_5m'));
    IF to_regclass(part) IS NOT NULL THEN
        RETURN false;
    END IF;
    EXECUTE format('CREATE TABLE %I (LIKE link_speed_5m INCLUDING ALL)', part);
    EXECUTE format('ALTER TABLE link_speed_5m ATTACH PARTITION %I FOR VALUES FROM (%L) TO (%L)', part,
                   month AT TIME ZONE 'Asia/Seoul', (month + interval '1 month') AT TIME ZONE 'Asia/Seoul');
    RETURN true;
END $$;

-- 보존 기간(keep_months: 가장 새 달까지 쳐서 몇 달)이 지난 달의 표 이름. 오래된 것부터.
-- 지금 시각이 아니라 저장된 가장 새 구간부터 센다. 시계가 몇 년 뒤로 잘못 맞춰져도 이력이 지워지지 않는다.
CREATE OR REPLACE FUNCTION expired_link_speed_months(keep_months integer) RETURNS SETOF text
LANGUAGE plpgsql STABLE AS $$
BEGIN
    IF keep_months IS NULL OR keep_months < 1 THEN
        RAISE EXCEPTION '보존 기간은 1달 이상이어야 한다: %', keep_months;
    END IF;
    RETURN QUERY
        SELECT c.relname::text
        FROM pg_inherits i JOIN pg_class c ON c.oid = i.inhrelid
        WHERE i.inhparent = 'link_speed_5m'::regclass
          AND c.relname < (SELECT 'link_speed_5m_' || to_char(max(window_start) AT TIME ZONE 'Asia/Seoul'
                                                              - make_interval(months => keep_months - 1), 'YYYYMM')
                           FROM link_speed_5m)
        ORDER BY 1;
END $$;

-- 보존 기간이 지난 달 가운데 가장 오래된 하나를 버리고 그 이름을 돌려준다. 없으면 NULL.
-- 누가 이력을 읽고 있으면 0.5초만 기다리고 실패한다. 더 기다리면 그동안 온 조회가 모두 뒤에 줄을 선다.
CREATE OR REPLACE FUNCTION drop_oldest_expired_link_speed_month(keep_months integer) RETURNS text
LANGUAGE plpgsql SET lock_timeout = '500ms' AS $$
DECLARE
    part text;
BEGIN
    SELECT m INTO part FROM expired_link_speed_months(keep_months) m ORDER BY m LIMIT 1;
    IF part IS NOT NULL THEN
        EXECUTE format('DROP TABLE %I', part);
    END IF;
    RETURN part;
END $$;

-- ── 표 만들기. 달마다 나누기 전의 표가 있으면 옮긴다. 모두 한 트랜잭션이라 중간에 실패하면 처음으로 되돌아간다 ─────

BEGIN;
SET LOCAL lock_timeout = '10s';
SELECT pg_advisory_xact_lock(hashtext('link_speed_5m')) \g /dev/null

-- CREATE TABLE IF NOT EXISTS 는 이미 있는 표를 그냥 두므로, 나누지 않은 옛 표는 이름을 바꿔 비켜 둔다.
-- 인덱스의 이름도 바꾼다. 그대로 두면 아래의 CREATE INDEX IF NOT EXISTS 가 옛 것을 보고 건너뛴다.
DO $$
BEGIN
    IF (SELECT relkind FROM pg_class WHERE oid = to_regclass('link_speed_5m')) = 'r' THEN
        ALTER TABLE link_speed_5m RENAME TO link_speed_5m_old;
        ALTER INDEX link_speed_5m_pkey RENAME TO link_speed_5m_old_pkey;
        ALTER INDEX link_speed_5m_window_idx RENAME TO link_speed_5m_old_window_idx;
    END IF;
END $$;

CREATE TABLE IF NOT EXISTS link_speed_5m (
    link_id       text NOT NULL,
    window_start  timestamptz NOT NULL,          -- 5분 구간이 시작한 시각
    speed_kmh     double precision NOT NULL,     -- 대표속도 (0.1km/h 단위). 점이 적으면 앞 30분에서 빌려 낸 값일 수 있다 (ADR 0027)
    vehicle_count integer NOT NULL,              -- 이 구간에 지나간 차량 수
    point_count   integer NOT NULL,              -- 이 구간의 점 수. 늦은 점이 더해질수록 커진다
    updated_at    timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (link_id, window_start)          -- 링크 하나의 기간 조회에 쓴다
) PARTITION BY RANGE (window_start);

-- 한 시각의 모든 링크를 보거나 가장 새 구간을 찾을 때 쓴다
CREATE INDEX IF NOT EXISTS link_speed_5m_window_idx ON link_speed_5m (window_start);

-- 이번 달과 다음 달. 그 뒤의 달은 집계가 미리 만든다
SELECT ensure_link_speed_month(now()),
       ensure_link_speed_month((date_trunc('month', now() AT TIME ZONE 'Asia/Seoul') + interval '1 month') AT TIME ZONE 'Asia/Seoul') \g /dev/null

DO $$
DECLARE
    rows_before bigint;
    sum_before  numeric;
    rows_after  bigint;
    sum_after   numeric;
BEGIN
    IF to_regclass('link_speed_5m_old') IS NULL THEN
        RETURN;
    END IF;
    PERFORM ensure_link_speed_month(month AT TIME ZONE 'Asia/Seoul')
    FROM (SELECT DISTINCT date_trunc('month', window_start AT TIME ZONE 'Asia/Seoul') AS month FROM link_speed_5m_old) months;
    INSERT INTO link_speed_5m (link_id, window_start, speed_kmh, vehicle_count, point_count, updated_at)
        SELECT link_id, window_start, speed_kmh, vehicle_count, point_count, updated_at FROM link_speed_5m_old;

    -- 체크섬은 행마다 낸 해시를 더한 값이다. 순서와 상관없고, 한 행만 달라져도 달라진다
    SELECT count(*), sum(hashtextextended(t::text, 0)::numeric) INTO rows_before, sum_before FROM link_speed_5m_old t;
    SELECT count(*), sum(hashtextextended(t::text, 0)::numeric) INTO rows_after, sum_after FROM link_speed_5m t;
    IF rows_before <> rows_after OR sum_before IS DISTINCT FROM sum_after THEN
        RAISE EXCEPTION '옮긴 앞뒤가 다르다: %행(체크섬 %) → %행(체크섬 %)', rows_before, sum_before, rows_after, sum_after;
    END IF;
    DROP TABLE link_speed_5m_old;
    RAISE NOTICE '이력을 달마다 나눈 표로 옮겼다: %행, 체크섬 %', rows_after, sum_after;
END $$;
COMMIT;
