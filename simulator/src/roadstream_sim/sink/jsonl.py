"""JSON Lines 출력: 한 줄에 레코드 하나."""

from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import TextIO

from roadstream_sim.sink.base import Sink


def dumps(record: dict) -> str:
    return json.dumps(record, ensure_ascii=False, separators=(",", ":"))


class JsonlSink(Sink):
    def __init__(self, path: Path | str):
        self.path = Path(path)
        self.path.parent.mkdir(parents=True, exist_ok=True)
        self._f: TextIO = open(self.path, "w", encoding="utf-8", newline="\n")
        self.count = 0

    def send(self, record: dict) -> None:
        self._f.write(dumps(record))
        self._f.write("\n")
        self.count += 1

    def flush(self) -> None:
        self._f.flush()

    def close(self) -> None:
        if not self._f.closed:
            self._f.close()


class StdoutSink(Sink):
    def __init__(self, stream: TextIO | None = None):
        self.stream = stream or sys.stdout
        self.count = 0

    def send(self, record: dict) -> None:
        self.stream.write(dumps(record) + "\n")
        self.count += 1

    def flush(self) -> None:
        self.stream.flush()
