"""띄워 둔 전체가 끝에서 끝까지 흐르는지 본다. 표준 라이브러리만 써서 설치할 것이 없다.

저장소에 있는 표본 GPS(20대가 10분 달린 것)의 시각만 지금 근처로 옮겨 수집기에 보내고,
지도 주소(nginx)로 링크별 속도가 나올 때까지 기다린다. 최신 값(Redis)과 이력(PostgreSQL)을 모두 본다.
이력은 키가 있어야 하므로 시험용 키를 발급해 쓰고, 끝나면 없앤다. 너무 자주 부르면 막히는지도 본다.
하나라도 어긋나면 이유를 적고 1 로 끝난다.

사용: python infra/ci/flow_check.py [속도를 기다릴 초]
"""
import gzip
import json
import os
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SAMPLE = ROOT / "matcher/src/test/resources/sample"
COLLECTOR, MAP, PROMETHEUS = "http://localhost:8080", "http://localhost:8085", "http://localhost:9091"
WAIT_SECONDS = int(sys.argv[1]) if len(sys.argv) > 1 else 90
MIN_LINKS = 100  # 표본의 한 구간에는 165개쯤 나온다
BATCH = 500


def check(ok, message):
    print(("통과  " if ok else "실패  ") + message, flush=True)
    if not ok:
        sys.exit(1)


def call(url, body=None, headers=None):
    request = urllib.request.Request(url, data=body, headers=headers or {})
    with urllib.request.urlopen(request, timeout=10) as response:
        return json.load(response)


def until(seconds, probe):
    """probe 가 값을 줄 때까지 1초마다 부른다. (값, 걸린 초) 를 돌려주고, 끝내 없으면 (None, 마지막 오류) 를 돌려준다."""
    start, last = time.monotonic(), "아직 없음"
    while time.monotonic() - start < seconds:
        try:
            if value := probe():
                return value, time.monotonic() - start
        except OSError as error:  # 503 이나 연결 거부. 아직 준비 중일 수 있다
            last = error
        time.sleep(1)
    return None, last


def api_key():
    """compose 와 같은 파일에서 읽는다. 자동 검사에서는 .env.example 이다."""
    path = ROOT / os.environ.get("COMPOSE_ENV_FILES", ".env")
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.startswith("COLLECTOR_API_KEY="):
            return line.split("=", 1)[1].strip()
    raise SystemExit(f"{path} 에 COLLECTOR_API_KEY 가 없다")


def key_sql(function):
    """API 키를 발급하거나 없앤다. 사람이 하는 것과 같은 명령이다."""
    command = ["docker", "exec", "roadstream-postgres", "psql", "-U", "roadstream", "-v", "ON_ERROR_STOP=1", "-qAtc", f"SELECT {function}('flow-check')"]
    return subprocess.run(command, check=True, capture_output=True, text=True).stdout.strip()


def status_of(url, headers=None):
    try:
        call(url, headers=headers)
        return 200
    except urllib.error.HTTPError as error:
        return error.code


def sample_points():
    """표본의 5분 구간 두 개가 지금보다 5분 넘게 앞에서 끝나도록 옮긴다. 점 사이의 간격과 도착 순서는 그대로다."""
    with gzip.open(SAMPLE / "gps.jsonl.gz", "rt", encoding="utf-8") as lines:
        points = [json.loads(line) for line in lines]
    now = datetime.now(timezone(timedelta(hours=9)))
    start = now.replace(minute=now.minute // 5 * 5, second=0, microsecond=0) - timedelta(minutes=15)
    shift = start - datetime.fromisoformat(points[0]["ts"])
    for point in points:
        point["ts"] = (datetime.fromisoformat(point["ts"]) + shift).isoformat(timespec="milliseconds")
    return points, start


def main():
    points, start = sample_points()
    headers = {"Content-Type": "application/json", "X-Api-Key": api_key()}
    accepted = sum(call(f"{COLLECTOR}/api/v1/gps", json.dumps(points[i:i + BATCH]).encode(), headers)["accepted"]
                   for i in range(0, len(points), BATCH))
    check(accepted == len(points), f"수집기가 받은 점 {accepted:,} / {len(points):,}")

    with gzip.open(SAMPLE / "links.geojson.gz", "rt", encoding="utf-8") as file:
        expected = len(json.load(file)["features"])
    links = len(call(f"{MAP}/api/v1/links")["features"])
    check(links == expected, f"지도 주소에서 받은 링크 {links} / {expected}")

    def latest():
        found = call(f"{MAP}/api/v1/speeds/latest")["links"]
        return found if len(found) >= MIN_LINKS else None
    found, detail = until(WAIT_SECONDS, latest)
    check(found, f"속도가 나온 링크 {len(found)}개 ({detail:.0f}초 만에)" if found
          else f"{WAIT_SECONDS}초를 기다려도 속도가 나온 링크가 {MIN_LINKS}개가 안 된다. 마지막 응답: {detail}")
    odd = [link for link in found if not 0 <= link["speed_kmh"] <= 150]
    check(not odd, f"속도가 모두 0~150km/h 안 (벗어난 링크 {len(odd)}개)")

    period = urllib.parse.urlencode({"from": start.isoformat(), "to": (start + timedelta(minutes=10)).isoformat()})
    one = f"{MAP}/api/v1/links/{urllib.parse.quote(found[0]['link_id'])}/speeds?{period}"
    check(status_of(one) == 401, "키 없이 부른 이력은 거절")
    key_sql("revoke_api_key")  # 앞 실행이 도중에 끊겨 남은 것
    key = {"X-Api-Key": key_sql("issue_api_key")}
    try:
        rows, detail = until(30, lambda: call(one, headers=key)["speeds"])
    finally:
        key_sql("revoke_api_key")
    check(rows, f"그 가운데 한 링크의 이력 {len(rows)}구간" if rows else f"이력이 비어 있다. 마지막 응답: {detail}")

    blocked, detail = until(15, lambda: status_of(one, key) == 401)
    check(blocked, f"없앤 키는 {detail:.0f}초 만에 막힘" if blocked else "없앤 키가 15초가 지나도 통한다")

    def all_up():
        targets = call(f"{PROMETHEUS}/api/v1/targets")["data"]["activeTargets"]
        return targets if targets and all(target["health"] == "up" for target in targets) else None
    targets, detail = until(60, all_up)
    check(targets, f"Prometheus 가 지표를 모으는 곳 {len(targets)}개가 모두 up" if targets
          else f"Prometheus 가 지표를 모으지 못하는 곳이 있다. 마지막 응답: {detail}")

    # 부를 때마다 다른 주소인 척한다. nginx 가 그 말을 믿으면 하나도 막히지 않는다
    codes = [status_of(f"{MAP}/api/v1/speeds/latest", {"X-Forwarded-For": f"203.0.113.{i}"}) for i in range(150)]
    check(429 in codes, f"주소를 속이며 이어서 부른 150번 가운데 {codes.count(429)}번 막힘")


if __name__ == "__main__":
    try:
        main()
    except OSError as error:
        check(False, f"{getattr(error, 'url', '응답')}: {error}")
