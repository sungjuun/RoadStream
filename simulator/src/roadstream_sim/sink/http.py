"""HTTP 출력: 레코드를 묶어 JSON 배열로 POST 한다.

수집기 API(경로, 응답 형식, 인증)는 2주차에 정한다. 지금은 형태만 잡아 둔 최소 구현으로,
표준 라이브러리 urllib 만 쓴다. 전송 실패 시 짧게 재시도한 뒤 예외를 던진다.
"""

from __future__ import annotations

import json
import time
import urllib.error
import urllib.request

from roadstream_sim.sink.base import Sink


class HttpSink(Sink):
    def __init__(self, url: str, batch_size: int = 100, timeout_s: float = 5.0, retries: int = 3):
        self.url = url
        self.batch_size = batch_size
        self.timeout_s = timeout_s
        self.retries = retries
        self._buf: list[dict] = []
        self.count = 0

    def send(self, record: dict) -> None:
        self._buf.append(record)
        if len(self._buf) >= self.batch_size:
            self.flush()

    def flush(self) -> None:
        if not self._buf:
            return
        body = json.dumps(self._buf, ensure_ascii=False).encode("utf-8")
        req = urllib.request.Request(
            self.url, data=body, method="POST", headers={"Content-Type": "application/json"}
        )
        for attempt in range(1, self.retries + 1):
            try:
                with urllib.request.urlopen(req, timeout=self.timeout_s) as resp:
                    resp.read()
                break
            except (urllib.error.URLError, TimeoutError):
                if attempt == self.retries:
                    raise
                time.sleep(0.5 * 2 ** (attempt - 1))
        self.count += len(self._buf)
        self._buf.clear()
