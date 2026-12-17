import json
import math
from datetime import datetime, timedelta, timezone

import numpy as np
import pytest

from conftest import make_grid_network
from roadstream_sim.config import CongestionConfig, CongestionRule, Config, DriverConfig
from roadstream_sim.engine import Simulation
from roadstream_sim.sink import JsonlSink
from roadstream_sim.traffic.congestion import CongestionModel
from roadstream_sim.vehicle.motion import Vehicle
from roadstream_sim.vehicle.trip import TripPlanner

KST = timezone(timedelta(hours=9))
T0 = datetime(2026, 12, 17, 12, 0, tzinfo=KST)


def make_vehicle(net, driver=None, congestion=None, seed=0):
    driver = driver or DriverConfig(speed_jitter_ms=0.0)
    congestion = congestion or CongestionModel(CongestionConfig(), net.links)
    planner = TripPlanner(net, min_trip_m=500)
    return Vehicle("V0001", net, planner, congestion, driver, np.random.default_rng(seed))


def drive(vehicle, seconds, dt=1.0, t0=T0):
    return [vehicle.step(t0 + timedelta(seconds=k * dt), dt) for k in range(int(seconds / dt))]


def test_trip_planner_respects_min_distance():
    net = make_grid_network(n=4)
    planner = TripPlanner(net, min_trip_m=800)
    rng = np.random.default_rng(1)
    for _ in range(20):
        route = planner.plan(rng)
        first, last = net.links[route[0]], net.links[route[-1]]
        assert net.node_distance_m(first.u, last.v) >= 800 - 1


def test_vehicle_moves_continuously_within_physical_limits():
    net = make_grid_network(n=4)
    driver = DriverConfig(speed_jitter_ms=0.0)
    v = make_vehicle(net, driver)
    states = drive(v, 600)
    for prev, cur in zip(states, states[1:]):
        jump = math.hypot(cur.x - prev.x, cur.y - prev.y)
        assert jump <= cur.speed_ms * 1.0 + 1e-6  # 1초 이동거리 ≤ 속도 × 1초 (모서리에서는 직선거리가 더 짧음)
        dv = cur.speed_ms - prev.speed_ms
        assert dv <= driver.max_accel_ms2 + 1e-9
    assert max(s.speed_ms for s in states) <= 50 / 3.6 * driver.speed_factor[1] + 1e-6
    assert v.trips_completed >= 1  # 600초면 4x4 격자(300m 간격) 통행을 한 번 이상 마친다


def test_free_flow_speed_matches_limit_times_driver_factor():
    net = make_grid_network(n=4)
    v = make_vehicle(net)
    states = drive(v, 600)[30:]
    mean_speed = np.mean([s.speed_ms for s in states])
    assert mean_speed == pytest.approx(50 / 3.6 * v.driver_factor, rel=0.05)


def test_vehicle_stops_and_waits_at_red_signal():
    net = make_grid_network(n=4, signals=True)
    driver = DriverConfig(speed_jitter_ms=0.0, signal_red_prob=1.0, signal_wait_s=(20, 20))
    v = make_vehicle(net, driver)
    states = drive(v, 300)
    stopped = [s for s in states if s.speed_ms == 0.0]
    assert stopped, "적신호 확률 1이면 반드시 정지해야 한다"
    # 정지 위치는 링크 끝(신호 위치)
    for s in stopped:
        assert s.offset_m == pytest.approx(net.links[s.link_id].length_xy, abs=1e-6)
    # 연속 정지 구간 길이 ≈ 대기 시간
    runs, cur = [], 0
    for s in states:
        if s.speed_ms == 0.0:
            cur += 1
        elif cur:
            runs.append(cur)
            cur = 0
    assert runs and all(20 <= r <= 22 for r in runs)


def test_congestion_reduces_speed():
    net = make_grid_network(n=4)
    rule = CongestionRule(name="전체", time="11:00-13:00", speed_factor=0.3)
    congestion = CongestionModel(CongestionConfig(rules=[rule]), net.links)
    jammed = make_vehicle(net, congestion=congestion)
    free = make_vehicle(net)
    jam_speed = np.mean([s.speed_ms for s in drive(jammed, 600)[60:]])
    free_speed = np.mean([s.speed_ms for s in drive(free, 600)[60:]])
    assert jam_speed == pytest.approx(free_speed * 0.3, rel=0.1)


# ------------------------------------------------------------------ 엔진


def _run(tmp_path, net, vehicles=5, minutes=2.0, seed=7, name="out"):
    cfg = Config.model_validate(
        {"simulation": {"vehicles": vehicles, "minutes": minutes, "warmup_s": 10, "seed": seed}}
    )
    out = tmp_path / name
    with JsonlSink(out / "gps.jsonl") as gps, JsonlSink(out / "truth.jsonl") as truth:
        stats = Simulation(cfg, net).run(gps, truth)
    read = lambda p: [json.loads(line) for line in p.read_text(encoding="utf-8").splitlines()]  # noqa: E731
    return stats, read(out / "gps.jsonl"), read(out / "truth.jsonl")


def test_engine_writes_one_record_per_vehicle_per_tick(tmp_path):
    net = make_grid_network(n=4)
    stats, gps, truth = _run(tmp_path, net, vehicles=5, minutes=2)
    assert stats.ticks == 120
    assert len(truth) == len(gps) == 5 * 120
    assert set(gps[0]) == {"vehicle_id", "ts", "lat", "lon", "speed_kmh", "heading_deg"}
    assert gps[0]["ts"] == "2026-12-17T07:00:00.000+09:00"
    assert {r["vehicle_id"] for r in gps} == {f"V000{i}" for i in range(1, 6)}
    # 노이즈가 없으면 관측 = 정답
    assert gps[0]["lat"] == pytest.approx(truth[0]["true_lat"], abs=1e-6)


def test_engine_is_reproducible_and_vehicle_streams_are_independent(tmp_path):
    net = make_grid_network(n=4)
    _, gps_a, _ = _run(tmp_path, net, vehicles=3, name="a")
    _, gps_b, _ = _run(tmp_path, net, vehicles=3, name="b")
    _, gps_c, _ = _run(tmp_path, net, vehicles=6, name="c")
    assert gps_a == gps_b  # 같은 seed → 같은 결과
    v1 = lambda recs: [r for r in recs if r["vehicle_id"] == "V0001"]  # noqa: E731
    assert v1(gps_a) == v1(gps_c)  # 차량 수를 늘려도 V0001 궤적은 그대로
