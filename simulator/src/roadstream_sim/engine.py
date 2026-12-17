"""시뮬레이션 루프: 가상 시계를 1틱씩 진행하며 GPS·정답 레코드를 만든다.

난수 스트림 분리
  seed 하나에서 '이동용'과 '노이즈용' 스트림을 나누고, 다시 차량마다 독립 스트림을 준다.
  그래서 노이즈 프리셋만 바꿔 돌리면 차량 궤적(정답)은 완전히 같고 노이즈만 달라진다.
  차량 수를 늘려도 기존 차량(V0001 …)의 궤적은 그대로다. 개선 전후 비교를 공정하게 하기 위해서다.

지연 도착
  지연된 레코드는 '도착 예정 시각' 순서의 힙에 넣었다가 그 시각이 되면 출력한다.
  그래서 출력 파일의 순서는 도착 순서이고, 측정 시각(ts)은 뒤섞일 수 있다.
"""

from __future__ import annotations

import heapq
import logging
import time
from dataclasses import asdict, dataclass
from datetime import datetime, timedelta
from typing import Protocol

import numpy as np

from roadstream_sim.config import Config
from roadstream_sim.gps.noise import NoNoise, Observation
from roadstream_sim.network.model import RoadNetwork
from roadstream_sim.sink.base import Sink
from roadstream_sim.traffic.congestion import CongestionModel
from roadstream_sim.vehicle.motion import TruthState, Vehicle
from roadstream_sim.vehicle.trip import TripPlanner

log = logging.getLogger(__name__)


class NoiseModel(Protocol):
    def observe(self, state: TruthState) -> Observation: ...


def iso(t: datetime) -> str:
    return t.isoformat(timespec="milliseconds")


@dataclass
class RunStats:
    vehicles: int
    ticks: int
    sim_start: str
    sim_end: str
    truth_records: int = 0
    gps_records: int = 0
    dropped: int = 0
    delayed: int = 0
    trips_completed: int = 0
    wall_s: float = 0.0

    def to_dict(self) -> dict:
        d = asdict(self)
        d["records_per_s"] = round(self.truth_records / self.wall_s) if self.wall_s else None
        return d


class Simulation:
    def __init__(self, cfg: Config, net: RoadNetwork, noise_factory=None):
        """noise_factory(rng) -> NoiseModel. 없으면 노이즈 없음."""
        self.cfg = cfg
        self.net = net
        sim = cfg.simulation
        n = sim.vehicles

        motion_seq, noise_seq = np.random.SeedSequence(sim.seed).spawn(2)
        motion_rngs = [np.random.default_rng(s) for s in motion_seq.spawn(n)]
        noise_rngs = [np.random.default_rng(s) for s in noise_seq.spawn(n)]

        self.congestion = CongestionModel(cfg.congestion, net.links)
        planner = TripPlanner(net, cfg.trip.min_trip_m)
        self.vehicles = [
            Vehicle(f"V{i + 1:04d}", net, planner, self.congestion, cfg.driver, motion_rngs[i]) for i in range(n)
        ]
        self.noise: list[NoiseModel] = [
            noise_factory(rng) if noise_factory else NoNoise() for rng in noise_rngs
        ]

    def run(self, gps_sink: Sink, truth_sink: Sink | None = None) -> RunStats:
        sim = self.cfg.simulation
        dt = sim.tick_s
        n_ticks = int(round(sim.minutes * 60 / dt))
        warmup_ticks = int(round(sim.warmup_s / dt))
        proj = self.net.proj
        stats = RunStats(
            vehicles=len(self.vehicles),
            ticks=n_ticks,
            sim_start=iso(sim.start),
            sim_end=iso(sim.start + timedelta(seconds=n_ticks * dt)),
        )
        wall0 = time.perf_counter()

        # 예열: 출력 없이 진행
        t0 = sim.start - timedelta(seconds=warmup_ticks * dt)
        for k in range(warmup_ticks):
            t = t0 + timedelta(seconds=k * dt)
            for v in self.vehicles:
                v.step(t, dt)

        delayed: list[tuple[float, int, dict]] = []  # (도착 epoch, 순번, 레코드)
        seq = 0
        log_every = max(1, int(300 / dt))  # 가상 5분마다 진행 로그
        next_wall = time.monotonic()

        for k in range(n_ticks):
            t = sim.start + timedelta(seconds=k * dt)
            ts = iso(t)
            epoch = t.timestamp()

            for v, noise in zip(self.vehicles, self.noise):
                st = v.step(t, dt)
                obs = noise.observe(st)
                true_lon, true_lat = proj.to_lonlat(st.x, st.y)

                if truth_sink is not None:
                    truth_sink.send(
                        {
                            "vehicle_id": v.vehicle_id,
                            "ts": ts,
                            "true_lat": round(true_lat, 7),
                            "true_lon": round(true_lon, 7),
                            "link_id": st.link_id,
                            "offset_m": round(st.offset_m, 2),
                            "true_speed_kmh": round(st.speed_ms * 3.6, 2),
                            "true_heading_deg": round(st.heading_deg, 1),
                            "dropped": obs.dropped,
                            "delay_s": round(obs.delay_s, 1),
                        }
                    )
                stats.truth_records += 1

                if obs.dropped:
                    stats.dropped += 1
                    continue
                lon, lat = proj.to_lonlat(obs.x, obs.y)
                rec = {
                    "vehicle_id": v.vehicle_id,
                    "ts": ts,
                    "lat": round(lat, 6),
                    "lon": round(lon, 6),
                    "speed_kmh": round(obs.speed_kmh, 1),
                    "heading_deg": round(obs.heading_deg, 1),
                }
                if obs.delay_s > 0:
                    stats.delayed += 1
                    heapq.heappush(delayed, (epoch + obs.delay_s, seq, rec))
                    seq += 1
                else:
                    gps_sink.send(rec)
                    stats.gps_records += 1

            # 이번 틱까지 도착한 지연 레코드 출력
            while delayed and delayed[0][0] <= epoch + dt:
                gps_sink.send(heapq.heappop(delayed)[2])
                stats.gps_records += 1

            if (k + 1) % log_every == 0:
                log.info("진행 %s (%d/%d 틱)", iso(t + timedelta(seconds=dt)), k + 1, n_ticks)

            if sim.mode == "realtime":
                next_wall += dt
                gps_sink.flush()
                time.sleep(max(0.0, next_wall - time.monotonic()))

        # 시뮬레이션 종료 후 도착하는 지연 레코드도 버리지 않고 도착 순서대로 내보낸다
        while delayed:
            gps_sink.send(heapq.heappop(delayed)[2])
            stats.gps_records += 1

        stats.trips_completed = sum(v.trips_completed for v in self.vehicles)
        stats.wall_s = round(time.perf_counter() - wall0, 2)
        return stats
