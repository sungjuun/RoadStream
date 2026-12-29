-- 제공 API 의 키. 여러 번 실행해도 결과가 같다 (ADR 0035).
--
--   발급: SELECT issue_api_key('이름');    키는 이때 한 번만 보인다. 잃어버리면 없애고 새로 발급한다
--   폐기: SELECT revoke_api_key('이름');   API 가 5초마다 목록을 다시 읽으므로 곧 막힌다
--   목록: SELECT name, created_at FROM api_key;
--
-- 키는 저장하지 않고 SHA-256 해시만 둔다. 이 표가 새어 나가도 키를 쓸 수 없다.
CREATE TABLE IF NOT EXISTS api_key (
    -- 지표에 그대로 쓰는 이름. anonymous 는 키 없는 요청을 가리킨다
    name       text        PRIMARY KEY CHECK (name ~ '^[a-z0-9-]{1,40}$' AND name <> 'anonymous'),
    key_sha256 text        NOT NULL UNIQUE,
    created_at timestamptz NOT NULL DEFAULT now()
);

CREATE OR REPLACE FUNCTION issue_api_key(new_name text) RETURNS text
LANGUAGE plpgsql AS $$
DECLARE
    -- 무작위 122비트. 앞의 rs_ 는 코드나 로그에 실수로 섞인 키를 찾기 쉽게 한다
    new_key text := 'rs_' || replace(gen_random_uuid()::text, '-', '');
BEGIN
    INSERT INTO api_key (name, key_sha256) VALUES (new_name, encode(sha256(convert_to(new_key, 'UTF8')), 'hex'));
    RETURN new_key;
END $$;

-- 없앴으면 true, 그런 이름이 없으면 false.
CREATE OR REPLACE FUNCTION revoke_api_key(old_name text) RETURNS boolean
LANGUAGE plpgsql AS $$
BEGIN
    DELETE FROM api_key WHERE name = old_name;
    RETURN FOUND;
END $$;
