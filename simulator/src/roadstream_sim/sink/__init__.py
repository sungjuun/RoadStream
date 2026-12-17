from pathlib import Path

from roadstream_sim.config import OutputConfig
from roadstream_sim.sink.base import Sink
from roadstream_sim.env import get_secret
from roadstream_sim.sink.http import HttpSink, HttpSinkError
from roadstream_sim.sink.jsonl import JsonlSink, StdoutSink


def make_http_sink(cfg: OutputConfig, batch_size: int | None = None, url: str | None = None) -> HttpSink:
    """API 키는 환경변수 또는 저장소 루트 .env 에서 읽는다 (코드·설정 파일에 넣지 않는다)."""
    return HttpSink(
        url or cfg.http_url,
        batch_size=batch_size or cfg.http_batch_size,
        api_key=get_secret(cfg.http_api_key_env),
        timeout_s=cfg.http_timeout_s,
        retries=cfg.http_retries,
    )


def make_gps_sink(cfg: OutputConfig) -> Sink:
    """설정에 맞는 GPS 출력부. 정답(truth)은 항상 파일로 따로 쓴다."""
    if cfg.sink == "jsonl":
        return JsonlSink(Path(cfg.dir) / "gps.jsonl")
    if cfg.sink == "stdout":
        return StdoutSink()
    if cfg.sink == "http":
        return make_http_sink(cfg)
    raise ValueError(f"알 수 없는 sink: {cfg.sink}")


__all__ = ["Sink", "JsonlSink", "StdoutSink", "HttpSink", "HttpSinkError", "make_gps_sink", "make_http_sink"]
