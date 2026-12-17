"""출력부 인터페이스.

엔진은 Sink 만 알고, 레코드가 파일로 가는지 HTTP 로 가는지는 모른다.
2주차에 수집기가 생기면 HttpSink 만 바꿔 끼우면 된다.
"""

from __future__ import annotations

from abc import ABC, abstractmethod


class Sink(ABC):
    @abstractmethod
    def send(self, record: dict) -> None:
        """레코드 하나를 보낸다(구현에 따라 버퍼에 쌓았다가 보낼 수 있다)."""

    def flush(self) -> None:
        """버퍼에 남은 레코드를 내보낸다."""

    def close(self) -> None:
        self.flush()

    def __enter__(self) -> "Sink":
        return self

    def __exit__(self, *exc) -> None:
        self.close()
