"""HTTP 출력: 레코드를 묶어 수집기(collector)로 POST 한다.

수집기 API 계약 (docs/api/collector.md)
  POST /api/v1/gps, 본문 = GPS 레코드 JSON 배열, 헤더 X-Api-Key
  202 {"accepted", "rejected", "errors": [{"index", "reason", "field"}]}  ← 일부 거부 포함
  400 본문 오류 / 401 키 오류 / 413 배치 초과  → 다시 보내도 같으므로 재시도하지 않는다
  503 (+ Retry-After) Kafka 장애 / 429 과부하 / 연결 실패 → 기다렸다가 같은 배치를 재시도

재시도 때문에 같은 레코드가 두 번 저장될 수 있다(at-least-once). 중복은 하류에서 제거한다.
표준 라이브러리 urllib 만 쓴다.
"""

from __future__ import annotations

import json
import logging
import time
import urllib.error
import urllib.request
from collections import Counter

from roadstream_sim.sink.base import Sink

log = logging.getLogger(__name__)

RETRYABLE_STATUS = {429, 500, 502, 503, 504}
MAX_RETRY_AFTER_S = 30.0


class HttpSinkError(RuntimeError):
    """재시도해도 소용없는 응답(4xx) 또는 재시도 소진."""


class HttpSink(Sink):
    def __init__(
        self,
        url: str,
        batch_size: int = 100,
        api_key: str | None = None,
        timeout_s: float = 10.0,
        retries: int = 5,
        backoff_s: float = 0.5,
        sleep=time.sleep,
    ):
        self.url = url
        self.batch_size = batch_size
        self.api_key = api_key
        self.timeout_s = timeout_s
        self.retries = retries
        self.backoff_s = backoff_s
        self._sleep = sleep  # 테스트에서 대기 없이 돌리기 위해 바꿔 끼운다
        self._buf: list[dict] = []

        # 통계 (replay 측정 결과에 쓴다)
        self.count = 0  # 전송 완료 레코드
        self.batches = 0
        self.retried = 0
        self.accepted = 0
        self.rejected = 0
        self.rejected_by_reason: Counter[str] = Counter()
        self.latencies_ms: list[float] = []  # 성공한 요청의 응답 시간

    def send(self, record: dict) -> None:
        self._buf.append(record)
        if len(self._buf) >= self.batch_size:
            self.flush()

    def flush(self) -> None:
        if not self._buf:
            return
        batch, self._buf = self._buf, []
        self._post(batch)

    # ------------------------------------------------------------------

    def _request(self, body: bytes) -> urllib.request.Request:
        headers = {"Content-Type": "application/json"}
        if self.api_key:
            headers["X-Api-Key"] = self.api_key
        return urllib.request.Request(self.url, data=body, method="POST", headers=headers)

    def _post(self, batch: list[dict]) -> None:
        body = json.dumps(batch, ensure_ascii=False, separators=(",", ":")).encode("utf-8")
        for attempt in range(self.retries + 1):
            t0 = time.perf_counter()
            try:
                with urllib.request.urlopen(self._request(body), timeout=self.timeout_s) as resp:
                    payload = resp.read()
                self.latencies_ms.append((time.perf_counter() - t0) * 1000)
                self._record_result(batch, payload)
                return
            except urllib.error.HTTPError as e:
                detail = e.read().decode("utf-8", "replace")[:300]
                if e.code not in RETRYABLE_STATUS:
                    raise HttpSinkError(f"수집기가 {e.code} 로 거부: {detail}") from e
                wait = self._retry_after(e) or self.backoff_s * 2**attempt
                reason = f"HTTP {e.code}"
            except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
                wait = self.backoff_s * 2**attempt
                reason = str(getattr(e, "reason", e))
            if attempt == self.retries:
                raise HttpSinkError(f"재시도 {self.retries}회 소진 ({reason}): {self.url}")
            self.retried += 1
            log.warning("전송 실패(%s), %.1f초 후 재시도 %d/%d", reason, wait, attempt + 1, self.retries)
            self._sleep(wait)

    @staticmethod
    def _retry_after(e: urllib.error.HTTPError) -> float | None:
        value = e.headers.get("Retry-After") if e.headers else None
        try:
            return min(float(value), MAX_RETRY_AFTER_S) if value is not None else None
        except ValueError:
            return None  # HTTP 날짜 형식은 지원하지 않는다

    def _record_result(self, batch: list[dict], payload: bytes) -> None:
        self.batches += 1
        self.count += len(batch)
        try:
            result = json.loads(payload or b"{}")
        except json.JSONDecodeError:
            result = {}
        self.accepted += int(result.get("accepted", len(batch)))
        self.rejected += int(result.get("rejected", 0))
        for err in result.get("errors", []):
            self.rejected_by_reason[err.get("reason", "UNKNOWN")] += 1

    def summary(self) -> dict:
        lat = sorted(self.latencies_ms)
        pick = lambda q: round(lat[min(int(q * len(lat)), len(lat) - 1)], 1) if lat else None  # noqa: E731
        return {
            "records_sent": self.count,
            "batches": self.batches,
            "accepted": self.accepted,
            "rejected": self.rejected,
            "rejected_by_reason": dict(self.rejected_by_reason),
            "retries": self.retried,
            "latency_ms": {"p50": pick(0.5), "p95": pick(0.95), "p99": pick(0.99), "max": pick(1.0)},
        }
