"""GPS 관측 모델: 실제 상태(TruthState)를 단말이 보내는 관측값으로 바꾼다."""

from __future__ import annotations

from dataclasses import dataclass

from roadstream_sim.vehicle.motion import TruthState


@dataclass
class Observation:
    x: float
    y: float
    speed_kmh: float
    heading_deg: float
    dropped: bool = False  # 신호 끊김으로 레코드가 만들어지지 않음
    delay_s: float = 0.0  # 측정 후 도착까지 지연


class NoNoise:
    """노이즈 없음: 관측값 = 실제값."""

    def observe(self, state: TruthState) -> Observation:
        return Observation(state.x, state.y, state.speed_ms * 3.6, state.heading_deg)
