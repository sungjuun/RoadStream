from pathlib import Path

from roadstream_sim.config import OutputConfig
from roadstream_sim.sink.base import Sink
from roadstream_sim.sink.http import HttpSink
from roadstream_sim.sink.jsonl import JsonlSink, StdoutSink


def make_gps_sink(cfg: OutputConfig) -> Sink:
    """설정에 맞는 GPS 출력부. 정답(truth)은 항상 파일로 따로 쓴다."""
    if cfg.sink == "jsonl":
        return JsonlSink(Path(cfg.dir) / "gps.jsonl")
    if cfg.sink == "stdout":
        return StdoutSink()
    if cfg.sink == "http":
        return HttpSink(cfg.http_url, batch_size=cfg.http_batch_size)
    raise ValueError(f"알 수 없는 sink: {cfg.sink}")


__all__ = ["Sink", "JsonlSink", "StdoutSink", "HttpSink", "make_gps_sink"]
