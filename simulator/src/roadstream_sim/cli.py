"""명령 진입점.

    python -m roadstream_sim build-network     # OSM 도로망 → data/network/
    python -m roadstream_sim run [옵션]         # GPS 생성 → data/output/
    python -m roadstream_sim render            # 도로망·궤적 지도 → data/output/map.html

simulator/ 폴더에서 실행한다(설정의 상대경로 기준).
"""

from __future__ import annotations

import argparse
import json
import logging
import sys
from datetime import datetime
from pathlib import Path

from roadstream_sim.config import Config, load_config

DEFAULT_CONFIG = Path("config/default.yaml")
log = logging.getLogger("roadstream_sim")


def _load(args) -> Config:
    path = Path(args.config) if args.config else (DEFAULT_CONFIG if DEFAULT_CONFIG.exists() else None)
    cfg = load_config(path)
    log.info("설정: %s", path or "(코드 기본값)")
    return cfg


def _apply_overrides(cfg: Config, args) -> Config:
    """CLI 옵션을 설정에 덮어쓰고 다시 검증한다."""
    data = cfg.model_dump()
    sim, out = data["simulation"], data["output"]
    if args.vehicles is not None:
        sim["vehicles"] = args.vehicles
    if args.minutes is not None:
        sim["minutes"] = args.minutes
    if args.start is not None:
        sim["start"] = datetime.fromisoformat(args.start)
    if args.seed is not None:
        sim["seed"] = args.seed
    if args.mode is not None:
        sim["mode"] = args.mode
    if args.noise is not None:
        data["noise"]["preset"] = args.noise
    if args.sink is not None:
        out["sink"] = args.sink
    if args.out_dir is not None:
        out["dir"] = Path(args.out_dir)
    return Config.model_validate(data)


# ---------------------------------------------------------------------------


def cmd_build_network(args) -> int:
    from roadstream_sim.network.build import build_network

    cfg = _load(args)
    stats = build_network(cfg.network)
    print(json.dumps(stats, ensure_ascii=False, indent=2))
    log.info("저장: %s", Path(cfg.network.dir).resolve())
    return 0


def cmd_run(args) -> int:
    from roadstream_sim.engine import Simulation
    from roadstream_sim.network.model import RoadNetwork
    from roadstream_sim.sink import JsonlSink, make_gps_sink

    cfg = _apply_overrides(_load(args), args)
    net = RoadNetwork.load(cfg.network.dir)
    noise_params = cfg.noise.resolve()
    log.info(
        "도로망 링크 %d개, 차량 %d대, %s부터 %.0f분, 노이즈 %s, seed %d",
        len(net.links), cfg.simulation.vehicles, cfg.simulation.start.isoformat(),
        cfg.simulation.minutes, cfg.noise.preset, cfg.simulation.seed,
    )

    noise_factory = None
    try:
        from roadstream_sim.gps.noise import GpsNoiseModel

        noise_factory = lambda rng: GpsNoiseModel(noise_params, rng, cfg.simulation.tick_s)  # noqa: E731
    except ImportError:
        pass

    out_dir = Path(cfg.output.dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    simulation = Simulation(cfg, net, noise_factory)
    for name, ids in simulation.congestion.affected().items():
        log.info("정체 규칙 '%s': 링크 %d개", name, len(ids))

    with make_gps_sink(cfg.output) as gps_sink, JsonlSink(out_dir / "truth.jsonl") as truth_sink:
        stats = simulation.run(gps_sink, truth_sink)

    meta = {"stats": stats.to_dict(), "noise": noise_params.model_dump(), "config": cfg.model_dump(mode="json")}
    with open(out_dir / "run_meta.json", "w", encoding="utf-8") as f:
        json.dump(meta, f, ensure_ascii=False, indent=2)
    print(json.dumps(stats.to_dict(), ensure_ascii=False, indent=2), file=sys.stderr)
    log.info("저장: %s", out_dir.resolve())
    return 0


def cmd_render(args) -> int:
    from roadstream_sim.render import render_map

    cfg = _load(args)
    if args.sample is not None:
        cfg.render.sample_vehicles = args.sample
    if args.out_dir is not None:
        cfg.output.dir = Path(args.out_dir)
        cfg.render.output = Path(args.out_dir) / "map.html"
    path = render_map(cfg)
    log.info("지도: %s", path.resolve())
    return 0


# ---------------------------------------------------------------------------


def build_parser() -> argparse.ArgumentParser:
    p = argparse.ArgumentParser(prog="roadstream_sim", description="RoadStream 가상 차량 GPS 시뮬레이터")
    p.add_argument("--config", help=f"설정 파일 (기본 {DEFAULT_CONFIG})")
    p.add_argument("-v", "--verbose", action="store_true", help="디버그 로그")
    sub = p.add_subparsers(dest="command", required=True)

    sub.add_parser("build-network", help="OSM 에서 도로망을 받아 링크 테이블로 저장")

    r = sub.add_parser("run", help="가상 차량 GPS 생성")
    r.add_argument("--vehicles", type=int, help="차량 수")
    r.add_argument("--minutes", type=float, help="출력 구간 길이(분)")
    r.add_argument("--start", help="시작 시각, 예) 2026-12-17T18:00:00+09:00")
    r.add_argument("--seed", type=int)
    r.add_argument("--noise", choices=["none", "low", "default", "high"], help="노이즈 프리셋")
    r.add_argument("--sink", choices=["jsonl", "stdout", "http"])
    r.add_argument("--mode", choices=["fast", "realtime"])
    r.add_argument("--out-dir", help="출력 폴더 (기본 data/output)")

    m = sub.add_parser("render", help="도로망과 차량 궤적을 HTML 지도로")
    m.add_argument("--sample", type=int, help="궤적을 그릴 차량 수")
    m.add_argument("--out-dir", help="run 결과 폴더 (기본 data/output)")
    return p


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="%(asctime)s %(levelname)s %(message)s",
        datefmt="%H:%M:%S",
        stream=sys.stderr,
    )
    handlers = {"build-network": cmd_build_network, "run": cmd_run, "render": cmd_render}
    return handlers[args.command](args)


if __name__ == "__main__":
    raise SystemExit(main())
