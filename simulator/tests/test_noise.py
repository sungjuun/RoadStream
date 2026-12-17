import json
import math

import numpy as np
import pytest

from conftest import make_grid_network
from roadstream_sim.config import Config, NoiseConfig, NoiseParams
from roadstream_sim.engine import Simulation
from roadstream_sim.gps.noise import GpsNoiseModel
from roadstream_sim.sink import JsonlSink
from roadstream_sim.vehicle.motion import TruthState

MOVING = TruthState(x=100.0, y=200.0, heading_deg=90.0, speed_ms=10.0, link_id="1-2-0", offset_m=5.0)
STOPPED = TruthState(x=100.0, y=200.0, heading_deg=90.0, speed_ms=0.0, link_id="1-2-0", offset_m=5.0)


def observe_many(params: NoiseParams, n: int, state=MOVING, seed=0):
    model = GpsNoiseModel(params, np.random.default_rng(seed))
    return model, [model.observe(state) for _ in range(n)]


def test_none_preset_is_exact():
    params = NoiseConfig(preset="none").resolve()
    _, obs = observe_many(params, 200)
    for o in obs:
        assert (o.x, o.y, o.speed_kmh, o.heading_deg) == (100.0, 200.0, 36.0, 90.0)
        assert not o.dropped and o.delay_s == 0


def test_mean_position_error_matches_setting():
    params = NoiseParams(position_error_m=(10, 10), dropout_start_prob=0, delay_prob=0)
    # ρ 가 크면 표본끼리 상관이 커서 평균이 천천히 수렴하므로 여러 단말을 모아 본다
    errors = []
    for seed in range(20):
        _, obs = observe_many(params, 3000, seed=seed)
        errors += [math.hypot(o.x - 100, o.y - 200) for o in obs]
    assert np.mean(errors) == pytest.approx(10.0, rel=0.05)


def test_per_vehicle_error_level_within_range():
    params = NoiseParams(position_error_m=(5, 15))
    levels = [GpsNoiseModel(params, np.random.default_rng(s)).mean_error_m for s in range(200)]
    assert min(levels) >= 5 and max(levels) <= 15
    assert np.std(levels) > 2  # 차량마다 다르다


@pytest.mark.parametrize("rho", [0.0, 0.9])
def test_position_error_autocorrelation(rho):
    params = NoiseParams(position_error_m=(10, 10), position_rho=rho, dropout_start_prob=0, delay_prob=0)
    _, obs = observe_many(params, 20000)
    ex = np.array([o.x - 100 for o in obs])
    lag1 = np.corrcoef(ex[:-1], ex[1:])[0, 1]
    assert lag1 == pytest.approx(rho, abs=0.03)


def test_dropout_fraction_and_runs():
    p, dur = 0.01, 10
    params = NoiseParams(dropout_start_prob=p, dropout_duration_s=(dur, dur), delay_prob=0)
    _, obs = observe_many(params, 50000)
    dropped = np.array([o.dropped for o in obs])
    # 한 주기 = 정상 구간(평균 (1-p)/p 틱) + 끊김 dur 틱
    expected = dur / (dur + (1 - p) / p)
    assert dropped.mean() == pytest.approx(expected, rel=0.15)
    # 끊김 구간 길이는 정확히 dur 틱 (연속 끊김이 겹치면 그 배수)
    runs, cur = [], 0
    for d in dropped:
        if d:
            cur += 1
        elif cur:
            runs.append(cur)
            cur = 0
    assert runs and all(r % dur == 0 for r in runs)


def test_delay_probability_and_range():
    params = NoiseParams(dropout_start_prob=0, delay_prob=0.05, delay_s=(5, 120))
    _, obs = observe_many(params, 20000)
    delays = [o.delay_s for o in obs if o.delay_s > 0]
    assert len(delays) / len(obs) == pytest.approx(0.05, rel=0.15)
    assert min(delays) >= 5 and max(delays) <= 120


def test_heading_random_when_stopped_and_speed_non_negative():
    params = NoiseParams(dropout_start_prob=0, delay_prob=0)
    _, moving = observe_many(params, 2000, MOVING)
    _, stopped = observe_many(params, 2000, STOPPED)
    assert np.std([o.heading_deg for o in moving]) < 10
    assert np.std([o.heading_deg for o in stopped]) > 80  # 균등분포 0~360 의 표준편차 ≈ 104
    assert all(o.speed_kmh >= 0 for o in stopped)


def test_engine_with_noise_drops_and_reorders(tmp_path):
    net = make_grid_network(n=4)
    cfg = Config.model_validate(
        {
            "simulation": {"vehicles": 10, "minutes": 10, "warmup_s": 0, "seed": 3},
            "noise": {"preset": "default", "overrides": {"delay_prob": 0.05, "dropout_start_prob": 0.01}},
        }
    )
    params = cfg.noise.resolve()
    sim = Simulation(cfg, net, lambda rng: GpsNoiseModel(params, rng))
    with JsonlSink(tmp_path / "gps.jsonl") as gps, JsonlSink(tmp_path / "truth.jsonl") as truth:
        stats = sim.run(gps, truth)
    gps_rows = [json.loads(x) for x in (tmp_path / "gps.jsonl").read_text(encoding="utf-8").splitlines()]
    truth_rows = [json.loads(x) for x in (tmp_path / "truth.jsonl").read_text(encoding="utf-8").splitlines()]

    assert len(truth_rows) == 10 * 600
    assert stats.dropped == sum(r["dropped"] for r in truth_rows) > 0
    assert len(gps_rows) == len(truth_rows) - stats.dropped  # 지연된 것도 결국 모두 도착
    ts = [r["ts"] for r in gps_rows]
    assert ts != sorted(ts)  # 지연 도착 때문에 순서가 뒤섞인다
    assert stats.delayed == sum(1 for r in truth_rows if r["delay_s"] > 0)


def test_noise_does_not_change_trajectories(tmp_path):
    """노이즈 설정만 바꾸면 정답 궤적은 같아야 한다 (난수 스트림 분리)."""
    net = make_grid_network(n=4)
    truths = []
    for preset in ("none", "high"):
        cfg = Config.model_validate({"simulation": {"vehicles": 3, "minutes": 3, "warmup_s": 0}, "noise": {"preset": preset}})
        params = cfg.noise.resolve()
        sim = Simulation(cfg, net, lambda rng, p=params: GpsNoiseModel(p, rng))
        out = tmp_path / preset
        with JsonlSink(out / "gps.jsonl") as gps, JsonlSink(out / "truth.jsonl") as truth:
            sim.run(gps, truth)
        rows = [json.loads(x) for x in (out / "truth.jsonl").read_text(encoding="utf-8").splitlines()]
        truths.append([(r["true_lat"], r["true_lon"], r["link_id"]) for r in rows])
    assert truths[0] == truths[1]
