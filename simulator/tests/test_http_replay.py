"""HttpSink 와 replay 를 가짜 수집기(로컬 HTTP 서버)로 검증한다."""

import json
import threading
from datetime import datetime, timedelta, timezone
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

import pytest

from roadstream_sim.env import get_secret, read_dotenv
from roadstream_sim.replay import parse_speed, replay
from roadstream_sim.sink.base import Sink
from roadstream_sim.sink.http import HttpSink, HttpSinkError

KST = timezone(timedelta(hours=9))


class FakeCollector:
    """응답 순서를 정해 둘 수 있는 가짜 수집기. 받은 요청(헤더·본문)을 기록한다."""

    def __init__(self, responses=None):
        self.responses = list(responses or [])  # [(status, headers, body)], 비면 202
        self.requests: list[dict] = []
        fake = self

        class Handler(BaseHTTPRequestHandler):
            def do_POST(self):  # noqa: N802
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                fake.requests.append({"headers": dict(self.headers), "body": body})
                if fake.responses:
                    status, headers, payload = fake.responses.pop(0)
                else:
                    rejected = [i for i, r in enumerate(body) if r.get("lat") is None]
                    status, headers = 202, {}
                    payload = {
                        "accepted": len(body) - len(rejected),
                        "rejected": len(rejected),
                        "errors": [{"index": i, "reason": "MISSING_FIELD", "field": "lat"} for i in rejected],
                    }
                data = json.dumps(payload).encode()
                self.send_response(status)
                for k, v in headers.items():
                    self.send_header(k, v)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(data)))
                self.end_headers()
                self.wfile.write(data)

            def log_message(self, *args):
                pass

        self.server = ThreadingHTTPServer(("127.0.0.1", 0), Handler)
        self.url = f"http://127.0.0.1:{self.server.server_address[1]}/api/v1/gps"
        threading.Thread(target=self.server.serve_forever, daemon=True).start()

    def close(self):
        self.server.shutdown()
        self.server.server_close()


@pytest.fixture
def collector():
    fakes = []

    def make(responses=None):
        f = FakeCollector(responses)
        fakes.append(f)
        return f

    yield make
    for f in fakes:
        f.close()


def rec(i: int, ts: str = "2026-12-17T07:00:00.000+09:00", **extra) -> dict:
    return {"vehicle_id": f"V{i:04d}", "ts": ts, "lat": 37.55, "lon": 126.92, "speed_kmh": 30.0, "heading_deg": 0.0, **extra}


# ------------------------------------------------------------------ HttpSink


def test_batches_and_api_key_header(collector):
    fake = collector()
    sink = HttpSink(fake.url, batch_size=3, api_key="secret")
    for i in range(7):
        sink.send(rec(i))
    sink.close()
    assert [len(r["body"]) for r in fake.requests] == [3, 3, 1]
    assert all(r["headers"]["X-Api-Key"] == "secret" for r in fake.requests)
    assert sink.count == sink.accepted == 7
    assert sink.batches == 3 and len(sink.latencies_ms) == 3


def test_partial_rejection_is_counted(collector):
    fake = collector()
    sink = HttpSink(fake.url, batch_size=10)
    sink.send(rec(1))
    sink.send(rec(2, lat=None))
    sink.close()
    assert (sink.accepted, sink.rejected) == (1, 1)
    assert sink.rejected_by_reason == {"MISSING_FIELD": 1}
    assert "X-Api-Key" not in fake.requests[0]["headers"]  # 키가 없으면 헤더도 없다


def test_retries_503_honouring_retry_after_then_succeeds(collector):
    fake = collector([(503, {"Retry-After": "5"}, {"error": "KAFKA_UNAVAILABLE"})])
    waits = []
    sink = HttpSink(fake.url, batch_size=2, sleep=waits.append)
    sink.send(rec(1))
    sink.send(rec(2))
    sink.close()
    assert waits == [5.0]  # Retry-After 를 따른다
    assert len(fake.requests) == 2 and fake.requests[0]["body"] == fake.requests[1]["body"]  # 같은 배치 재전송
    assert sink.retried == 1 and sink.accepted == 2


def test_client_errors_are_not_retried(collector):
    fake = collector([(401, {}, {"error": "UNAUTHORIZED"})])
    sink = HttpSink(fake.url, batch_size=1, sleep=lambda s: None)
    with pytest.raises(HttpSinkError, match="401"):
        sink.send(rec(1))
    assert len(fake.requests) == 1


def test_gives_up_after_retries(collector):
    fake = collector([(503, {}, {})] * 3)
    waits = []
    sink = HttpSink(fake.url, batch_size=1, retries=2, backoff_s=0.5, sleep=waits.append)
    with pytest.raises(HttpSinkError, match="소진"):
        sink.send(rec(1))
    assert waits == [0.5, 1.0]  # 지수 백오프
    assert len(fake.requests) == 3


def test_connection_refused_is_retried_then_fails():
    sink = HttpSink("http://127.0.0.1:9/api/v1/gps", batch_size=1, retries=1, timeout_s=1, sleep=lambda s: None)
    with pytest.raises(HttpSinkError):
        sink.send(rec(1))
    assert sink.retried == 1


# ------------------------------------------------------------------ .env


def test_get_secret_prefers_env_then_dotenv(tmp_path, monkeypatch):
    (tmp_path / ".env").write_text("# 주석\nCOLLECTOR_API_KEY=from-file\nOTHER = 'x'\n", encoding="utf-8")
    sub = tmp_path / "simulator"
    sub.mkdir()
    monkeypatch.delenv("COLLECTOR_API_KEY", raising=False)
    assert get_secret("COLLECTOR_API_KEY", start=sub) == "from-file"  # 상위 폴더의 .env
    monkeypatch.setenv("COLLECTOR_API_KEY", "from-env")
    assert get_secret("COLLECTOR_API_KEY", start=sub) == "from-env"
    assert read_dotenv(tmp_path / ".env")["OTHER"] == "x"


# ------------------------------------------------------------------ replay


class ListSink(Sink):
    def __init__(self):
        self.sent, self.flushes = [], 0

    def send(self, record):
        self.sent.append(record)

    def flush(self):
        self.flushes += 1


def ts(sec: float) -> str:
    return (datetime(2026, 12, 17, 7, 0, 0, tzinfo=KST) + timedelta(seconds=sec)).isoformat(timespec="milliseconds")


# 도착 순서: 0초 2건, 1초 1건 + 0초에 측정된 지연분 1건, 2초 1건
RECORDS = [rec(1, ts(0)), rec(2, ts(0)), rec(1, ts(1)), rec(3, ts(0)), rec(1, ts(2))]


class FakeClock:
    def __init__(self):
        self.t = 100.0

    def __call__(self):
        return self.t

    def sleep(self, s):
        self.t += s


def test_replay_speed_paces_by_arrival_clock_and_shifts_ts():
    clock = FakeClock()
    sink = ListSink()
    now = datetime(2026, 12, 17, 15, 0, 0, tzinfo=KST)
    stats = replay(RECORDS, sink, speed=2.0, retime="shift", clock=clock, sleep=clock.sleep, now=lambda tz: now)
    assert stats.records == 5 and stats.late_records == 1
    assert stats.data_span_s == 2.0
    assert clock.t == pytest.approx(101.0)  # 데이터 2초를 2배속 → 1초
    # shift: 첫 레코드가 now, 간격·지연 관계 유지
    assert [r["ts"][11:19] for r in sink.sent] == ["15:00:00", "15:00:00", "15:00:01", "15:00:00", "15:00:02"]
    assert sink.sent[0]["ts"].endswith("+09:00")


def test_replay_max_speed_does_not_sleep_and_now_retime_keeps_lateness():
    clock = FakeClock()
    sink = ListSink()
    now = datetime(2026, 12, 17, 15, 0, 0, tzinfo=KST)
    replay(RECORDS, sink, speed=None, clock=clock, sleep=clock.sleep, now=lambda tz: now)  # auto → now
    assert clock.t == 100.0
    # now: ts = 지금 - (도착 시계 - 원래 ts) → 지연 레코드만 과거, 나머지는 '지금'
    assert [r["ts"][11:19] for r in sink.sent] == ["15:00:00", "15:00:00", "15:00:00", "14:59:59", "15:00:00"]


def test_replay_none_keeps_original_ts_and_end_to_end_with_http(collector):
    fake = collector()
    sink = HttpSink(fake.url, batch_size=100)
    replay(RECORDS, sink, speed=None, retime="none")
    sent = [r for req in fake.requests for r in req["body"]]
    assert [r["ts"] for r in sent] == [r["ts"] for r in RECORDS]
    assert sink.accepted == 5


def test_parse_speed():
    assert parse_speed("max") is None
    assert parse_speed("10") == 10.0
    with pytest.raises(ValueError):
        parse_speed("0")
