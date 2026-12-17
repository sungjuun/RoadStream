"""GPS 관측 모델: 실제 상태(TruthState)를 단말이 보내는 관측값으로 바꾼다.

1) 위치 오차 — 시간 상관이 있는 2차원 정규 오차 (AR(1) 과정)
     e(t) = ρ·e(t-1) + √(1-ρ²)·N(0, σ)      (x, y 축 각각)
   실제 GPS 오차는 위성 배치·건물 반사(다중경로) 때문에 몇 초~수십 초에 걸쳐 천천히 흐른다.
   매초 독립 오차(ρ=0)를 쓰면 점들이 실제 궤적 주변에 고르게 흩어져 평균만 내도 거의 정답이
   되므로 맵매칭이 실제보다 쉬워진다. √(1-ρ²) 를 곱하면 ρ 와 무관하게 오차의 분산이 σ² 로 유지된다.

   σ 는 차량마다 '평균 위치 오차' m 을 position_error_m 범위에서 뽑아 정한다(단말 품질 차이).
   2차원 등방 정규 오차의 크기(거리)는 레일리 분포를 따르고 평균이 σ·√(π/2) 이므로
   σ = m / √(π/2) 로 바꿔 쓴다. 즉 설정값 '5~15m' 는 그대로 '평균 오차 거리' 를 뜻한다.

2) 속도·방향 오차 — 정규 오차. 저속(low_speed_kmh 미만)에서는 방향값을 무작위로 낸다.
   정지 중인 GPS 의 방향은 실제로 의미가 없고, 맵매칭이 저속 방향값을 믿지 않게 하려는 장치다.

3) 신호 끊김 — 매 틱 dropout_start_prob 확률로 끊김이 시작되고, dropout_duration_s 동안
   레코드가 만들어지지 않는다(터널, 고가 아래, 고층 빌딩 사이).

4) 지연 도착 — delay_prob 확률로 레코드가 delay_s 만큼 늦게 도착한다(통신 재전송, 단말 버퍼링).
   측정 시각은 그대로라서 수집 측에서 보면 순서가 뒤바뀐 데이터가 된다.
"""

from __future__ import annotations

import math
from dataclasses import dataclass

import numpy as np

from roadstream_sim.config import NoiseParams
from roadstream_sim.vehicle.motion import TruthState

RAYLEIGH_MEAN = math.sqrt(math.pi / 2)  # 레일리 분포 평균 / σ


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


class GpsNoiseModel:
    """차량 한 대의 GPS 단말. 오차 상태(AR, 끊김)를 차량별로 따로 가진다."""

    def __init__(self, params: NoiseParams, rng: np.random.Generator, tick_s: float = 1.0):
        self.p = params
        self.rng = rng
        self.tick_s = tick_s
        self.mean_error_m = float(rng.uniform(*params.position_error_m))
        self.sigma = self.mean_error_m / RAYLEIGH_MEAN
        # ρ 는 1초 기준. 틱 간격이 다르면 ρ^tick 으로 맞춘다
        self.rho = params.position_rho**tick_s
        self._innov = math.sqrt(1 - self.rho**2) * self.sigma
        # 정상상태에서 시작 (첫 점부터 오차 크기가 σ 수준)
        self.ex = float(rng.normal(0, self.sigma)) if self.sigma > 0 else 0.0
        self.ey = float(rng.normal(0, self.sigma)) if self.sigma > 0 else 0.0
        self.dropout_left = 0

    def _update_position_error(self) -> None:
        if self.sigma == 0:
            return
        self.ex = self.rho * self.ex + self._innov * float(self.rng.normal())
        self.ey = self.rho * self.ey + self._innov * float(self.rng.normal())

    def _dropped(self) -> bool:
        if self.dropout_left > 0:
            self.dropout_left -= 1
            return True
        if self.rng.random() < self.p.dropout_start_prob * self.tick_s:
            lo, hi = self.p.dropout_duration_s
            duration_s = float(self.rng.uniform(lo, hi))
            self.dropout_left = max(math.ceil(duration_s / self.tick_s) - 1, 0)
            return True
        return False

    def observe(self, state: TruthState) -> Observation:
        # 끊김 중에도 오차는 물리적으로 계속 변하므로 먼저 갱신한다
        self._update_position_error()
        if self._dropped():
            return Observation(state.x, state.y, 0.0, 0.0, dropped=True)

        p = self.p
        true_kmh = state.speed_ms * 3.6
        speed = max(0.0, true_kmh + float(self.rng.normal(0, p.speed_sigma_kmh))) if p.speed_sigma_kmh else true_kmh
        if true_kmh < p.low_speed_kmh:
            heading = float(self.rng.uniform(0, 360))
        else:
            heading = (state.heading_deg + float(self.rng.normal(0, p.heading_sigma_deg))) % 360 if p.heading_sigma_deg else state.heading_deg

        delay = 0.0
        if p.delay_prob and self.rng.random() < p.delay_prob:
            delay = float(self.rng.uniform(*p.delay_s))

        return Observation(state.x + self.ex, state.y + self.ey, speed, heading, delay_s=delay)
