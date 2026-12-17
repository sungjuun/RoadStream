"""replay: 이미 만든 gps.jsonl 을 수집기로 다시 보낸다.

왜 필요한가
  매번 새로 생성하지 않고 '같은 입력'을 반복해서 보낼 수 있어, 부하 측정과 개선 전후 비교가 공정해진다.
  gps.jsonl 의 줄 순서는 도착 순서라서 지연 도착(순서 뒤바뀜)도 그대로 재현된다.

도착 시계
  파일에는 도착 시각이 따로 없다. 대신 "지금까지 본 ts 의 최댓값"을 도착 시계로 쓴다.
  시뮬레이터는 매 틱 그 시각의 레코드와 그때 도착한 지연 레코드를 내보내므로,
  지연 레코드는 ts 가 도착 시계보다 과거인 레코드로 나타난다.

속도(--speed)
  1, 10 …: 도착 시계가 1초 진행할 때마다 실제로 1/speed 초 기다린다. 틱마다 모인 레코드를 한 번에 보낸다.
  max    : 기다리지 않고 batch_size 만큼 모이는 대로 보낸다 (수집기 최대 처리량 측정용).

시각 다시 쓰기(--retime)
  수집기는 수신 시각 기준 1시간보다 오래되거나 60초보다 미래인 ts 를 거부한다. 그래서 보낼 때 ts 를 옮긴다.
  shift: 모든 ts 를 같은 양만큼 옮겨 첫 레코드가 '지금'이 되게 한다. 시간 간격이 그대로 → speed 1 에 적합.
  now  : ts = 보내는 순간 - (도착 시계 - 원래 ts). 지연 정도는 유지되지만 틱 간격은 압축된다
         → speed > 1 이나 max 에서 미래 시각 거부를 피하기 위한 방식 (수집기 부하 측정용 데이터).
  none : 원래 ts 그대로.
  auto : speed 1 이면 shift, 아니면 now.
"""

from __future__ import annotations

import json
import time
from collections.abc import Callable, Iterable, Iterator
from dataclasses import dataclass
from datetime import datetime
from pathlib import Path
from typing import Literal

from roadstream_sim.sink.base import Sink

Retime = Literal["auto", "shift", "now", "none"]


def iter_jsonl(path: Path | str, limit: int | None = None) -> Iterator[dict]:
    with open(path, encoding="utf-8") as f:
        for i, line in enumerate(f):
            if limit is not None and i >= limit:
                return
            if line.strip():
                yield json.loads(line)


def parse_speed(value: str) -> float | None:
    """'max' → None (무제한), 그 외 양수."""
    if value.lower() == "max":
        return None
    speed = float(value)
    if speed <= 0:
        raise ValueError("speed 는 양수 또는 max")
    return speed


def iso(t: datetime) -> str:
    return t.isoformat(timespec="milliseconds")


@dataclass
class ReplayStats:
    records: int = 0
    late_records: int = 0  # 도착 시계보다 과거 ts (= 지연 도착분)
    data_span_s: float = 0.0  # 원본 도착 시계가 흐른 시간
    wall_s: float = 0.0

    def to_dict(self) -> dict:
        return {
            "records": self.records,
            "late_records": self.late_records,
            "data_span_s": round(self.data_span_s, 1),
            "wall_s": round(self.wall_s, 2),
            "records_per_s": round(self.records / self.wall_s) if self.wall_s else None,
        }


def replay(
    records: Iterable[dict],
    sink: Sink,
    speed: float | None = 1.0,
    retime: Retime = "auto",
    clock: Callable[[], float] = time.monotonic,
    sleep: Callable[[float], None] = time.sleep,
    now: Callable[[datetime], datetime] | None = None,
) -> ReplayStats:
    """records 를 도착 순서대로 sink 로 보낸다. now(tz) 는 현재 시각 (테스트에서 고정 가능)."""
    now = now or (lambda tz: datetime.now(tz))
    mode = ("shift" if speed == 1.0 else "now") if retime == "auto" else retime
    stats = ReplayStats()
    wall0 = clock()
    ts0: datetime | None = None
    arrival: datetime | None = None  # 도착 시계
    shift = None

    for rec in records:
        t = datetime.fromisoformat(rec["ts"])
        if ts0 is None:
            ts0 = arrival = t
            shift = now(t.tzinfo) - ts0
        if t > arrival:
            # 도착 시계가 진행 → 직전 틱까지 모인 레코드를 보내고, 속도에 맞춰 기다린다
            if speed is not None:
                sink.flush()
                target = wall0 + (t - ts0).total_seconds() / speed
                sleep(max(0.0, target - clock()))
            arrival = t
        elif t < arrival:
            stats.late_records += 1

        if mode == "shift":
            new_t = t + shift
        elif mode == "now":
            new_t = now(t.tzinfo) - (arrival - t)
        else:
            new_t = t
        sink.send({**rec, "ts": iso(new_t)})
        stats.records += 1

    sink.flush()
    if ts0 is not None:
        stats.data_span_s = (arrival - ts0).total_seconds()
    stats.wall_s = clock() - wall0
    return stats
