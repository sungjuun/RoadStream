"""차량 이동: 경로를 따라 1틱(기본 1초)씩 전진한다.

속도 결정
  목표속도 = 제한속도 × 운전자 성향 × 정체 배율 + 흔들림
  실제속도는 가속/감속 한계 안에서 목표속도를 따라간다.

신호 대기
  링크에 들어갈 때 그 링크의 신호등마다 적신호 여부를 미리 정한다(확률 signal_red_prob).
  적신호면 정지선까지 남은 거리 d 에서 허용속도 √(2·감속도·d) 로 속도를 줄여 멈추고,
  signal_wait_s 범위에서 정한 시간만큼 기다린다. 다음 링크의 정지선도 미리 보고 감속한다.
  (짧은 링크 끝에 신호가 있어도 급정거하지 않게 하기 위해서)
"""

from __future__ import annotations

import math
from dataclasses import dataclass
from datetime import datetime

import numpy as np

from roadstream_sim.config import DriverConfig
from roadstream_sim.network.model import Link, RoadNetwork
from roadstream_sim.traffic.congestion import CongestionModel
from roadstream_sim.vehicle.trip import TripPlanner

MIN_CRUISE_MS = 1.0  # 정체가 심해도 신호 대기가 아니면 이 속도 이상으로 움직인다
JITTER_RHO = 0.9  # 목표속도 흔들림의 시간 상관


@dataclass
class TruthState:
    """한 틱의 실제 상태 (노이즈 전)."""

    x: float
    y: float
    heading_deg: float
    speed_ms: float
    link_id: str
    offset_m: float


class Vehicle:
    def __init__(
        self,
        vehicle_id: str,
        net: RoadNetwork,
        planner: TripPlanner,
        congestion: CongestionModel,
        driver: DriverConfig,
        rng: np.random.Generator,
    ):
        self.vehicle_id = vehicle_id
        self.net = net
        self.planner = planner
        self.congestion = congestion
        self.driver = driver
        self.rng = rng

        self.driver_factor = float(rng.uniform(*driver.speed_factor))
        self.jitter = 0.0
        self.wait_s = 0.0
        self.trips_completed = 0

        self.route: list[str] = []
        self.idx = 0
        self.link: Link
        self._stops: dict[int, list[float]] = {}  # 경로상 링크 index → 남은 적신호 정지 위치
        self._set_route(planner.plan(rng))

        # 모든 차가 링크 시작점·정지 상태에서 출발하지 않도록 위치와 속도를 흩어 놓는다
        self.offset = float(rng.uniform(0, self.link.length_xy))
        self._stops[0] = [s for s in self._stops[0] if s > self.offset]
        self.speed = self._base_target() * float(rng.uniform(0.5, 1.0))
        self.heading = self.link.point_at(self.offset)[2]

    # ------------------------------------------------------------------ 경로/신호

    def _decide_stops(self, link: Link) -> list[float]:
        p = self.driver.signal_red_prob
        return [s for s in link.signal_offsets_m if self.rng.random() < p]

    def _set_route(self, route: list[str]) -> None:
        self.route = route
        self._stops = {}
        self._enter(0)

    def _enter(self, idx: int) -> None:
        self.idx = idx
        self.link = self.net.links[self.route[idx]]
        if idx not in self._stops:
            self._stops[idx] = self._decide_stops(self.link)
        self._stops.pop(idx - 1, None)
        # 다음 링크 신호도 미리 정해 둔다 (감속 미리보기용)
        if idx + 1 < len(self.route) and idx + 1 not in self._stops:
            self._stops[idx + 1] = self._decide_stops(self.net.links[self.route[idx + 1]])

    def _advance_link(self) -> None:
        if self.idx + 1 < len(self.route):
            self._enter(self.idx + 1)
        else:
            self.trips_completed += 1
            self._set_route(self.planner.plan(self.rng, origin=self.link.v))

    def _distance_to_next_stop(self) -> float | None:
        here = self._stops.get(self.idx)
        if here:
            return here[0] - self.offset
        nxt = self._stops.get(self.idx + 1)
        if nxt:
            return (self.link.length_xy - self.offset) + nxt[0]
        return None

    # ------------------------------------------------------------------ 속도

    def _base_target(self, t: datetime | None = None) -> float:
        factor = self.congestion.factor(self.link.link_id, t) if t is not None else 1.0
        return self.link.speed_limit_kmh / 3.6 * self.driver_factor * factor

    def _target_speed(self, t: datetime) -> float:
        sigma = self.driver.speed_jitter_ms
        # AR(1): 흔들림이 매초 튀지 않고 부드럽게 변한다. √(1-ρ²) 를 곱해 정상상태 표준편차를 sigma 로 유지
        self.jitter = JITTER_RHO * self.jitter + math.sqrt(1 - JITTER_RHO**2) * float(self.rng.normal(0, sigma))
        target = max(MIN_CRUISE_MS, self._base_target(t) + self.jitter)

        d = self._distance_to_next_stop()
        if d is not None:
            # 남은 거리 d 에서 감속도 b 로 딱 멈출 수 있는 속도 √(2bd).
            # 여유 거리를 빼면 정지선 직전에서 속도가 0 이 되어 영영 도달하지 못하므로 빼지 않는다.
            # (d ≤ 2b 이면 √(2bd)·1초 ≥ d 라서 다음 틱에 반드시 정지선에 닿는다)
            target = min(target, math.sqrt(2 * self.driver.max_decel_ms2 * max(d, 0.0)))
        return target

    # ------------------------------------------------------------------ 한 틱

    def step(self, t: datetime, dt: float) -> TruthState:
        if self.wait_s > 0:
            self.wait_s -= dt
            self.speed = 0.0
            return self._state()

        target = self._target_speed(t)
        accel, decel = self.driver.max_accel_ms2, self.driver.max_decel_ms2
        # 정지선 앞 감속은 비상 시 2배 감속까지 허용
        dv = min(max(target - self.speed, -2 * decel * dt), accel * dt)
        self.speed = max(0.0, self.speed + dv)
        remaining = self.speed * dt

        while True:
            stops = self._stops.get(self.idx)
            if stops and self.offset + remaining >= stops[0] - 1e-6:
                # 정지선 도달: 그 자리에서 멈추고 대기 시작
                self.offset = stops.pop(0)
                self.speed = 0.0
                self.wait_s = float(self.rng.uniform(*self.driver.signal_wait_s))
                break
            to_end = self.link.length_xy - self.offset
            if remaining < to_end:
                self.offset += remaining
                break
            remaining -= to_end
            self._advance_link()
            self.offset = 0.0

        return self._state()

    def _state(self) -> TruthState:
        x, y, h = self.link.point_at(self.offset)
        if self.speed > 0:
            self.heading = h
        return TruthState(x, y, self.heading, self.speed, self.link.link_id, self.offset)
