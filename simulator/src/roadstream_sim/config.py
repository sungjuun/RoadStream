"""시뮬레이터 설정: YAML 로딩과 검증.

설정은 config/default.yaml 에 두고, CLI 옵션으로 일부를 덮어쓴다.
pydantic 으로 타입과 범위를 검증해 잘못된 값이 시뮬레이션 도중이 아니라
시작 시점에 바로 드러나게 한다.
"""

from __future__ import annotations

import re
from datetime import datetime
from pathlib import Path
from typing import Literal

import yaml
from pydantic import BaseModel, Field, field_validator, model_validator

# ---------------------------------------------------------------------------
# 도로망
# ---------------------------------------------------------------------------

# 안전속도 5030(도시부 일반도로 50, 이면도로 30)과 도로 등급을 기준으로 한 기본값.
# OSM 에 maxspeed 태그가 없을 때만 쓴다.
DEFAULT_SPEED_BY_HIGHWAY: dict[str, float] = {
    "motorway": 100,
    "motorway_link": 60,
    "trunk": 80,
    "trunk_link": 50,
    "primary": 60,
    "primary_link": 40,
    "secondary": 50,
    "secondary_link": 40,
    "tertiary": 50,
    "tertiary_link": 40,
    "unclassified": 40,
    "residential": 30,
    "living_street": 20,
}

# 기본 포함 도로: 간선도로와 램프. 중요도 순서이기도 하다
# (병합된 링크에 등급이 여러 개면 앞쪽 등급을 대표로 쓴다).
DEFAULT_HIGHWAY_INCLUDE: list[str] = [
    "motorway", "trunk", "primary", "secondary", "tertiary",
    "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link",
]


class NetworkConfig(BaseModel):
    place: str = "Mapo-gu, Seoul, South Korea"
    highway_include: list[str] = Field(default_factory=lambda: list(DEFAULT_HIGHWAY_INCLUDE))
    default_speed_kmh: dict[str, float] = Field(default_factory=lambda: dict(DEFAULT_SPEED_BY_HIGHWAY))
    fallback_speed_kmh: float = 50
    assume_intersection_signals: bool = Field(
        True, description="OSM 신호등 태그가 드물어, 일반도로 교차로에 신호가 있다고 가정할지"
    )
    dir: Path = Path("data/network")
    cache_dir: Path = Path("data/cache")


# ---------------------------------------------------------------------------
# 시뮬레이션 / 운전자 / 통행
# ---------------------------------------------------------------------------


class SimulationConfig(BaseModel):
    vehicles: int = Field(100, ge=1)
    start: datetime = datetime.fromisoformat("2026-12-17T07:00:00+09:00")
    minutes: float = Field(30, gt=0)
    warmup_s: int = Field(120, ge=0, description="출력 전에 차량을 미리 달리게 하는 시간(정지 출발 왜곡 제거)")
    tick_s: float = Field(1.0, gt=0)
    seed: int = 42
    mode: Literal["fast", "realtime"] = "fast"

    @field_validator("start")
    @classmethod
    def _require_tz(cls, v: datetime) -> datetime:
        if v.tzinfo is None:
            raise ValueError("start 에는 시간대(예: +09:00)가 있어야 한다")
        return v


class DriverConfig(BaseModel):
    speed_factor: tuple[float, float] = (0.8, 1.05)  # 제한속도 대비 운전자 성향
    max_accel_ms2: float = Field(2.5, gt=0)
    max_decel_ms2: float = Field(3.0, gt=0)
    speed_jitter_ms: float = Field(0.8, ge=0, description="목표속도 흔들림(AR 과정의 표준편차)")
    signal_red_prob: float = Field(0.4, ge=0, le=1)
    signal_wait_s: tuple[float, float] = (5, 60)


class TripConfig(BaseModel):
    min_trip_m: float = Field(1000, ge=0, description="출발지-목적지 최소 직선거리")


# ---------------------------------------------------------------------------
# 정체
# ---------------------------------------------------------------------------

_TIME_RANGE = re.compile(r"^(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})$")


class LinkSelector(BaseModel):
    """링크 선택 조건. 지정한 항목은 모두 만족해야 하고(AND), 항목 안의 값은 하나만 맞으면 된다(OR).
    아무것도 지정하지 않으면 전체 링크가 대상이다."""

    link_ids: list[str] | None = None
    name_contains: list[str] | None = None
    highway: list[str] | None = None
    bbox: tuple[float, float, float, float] | None = Field(
        None, description="min_lon, min_lat, max_lon, max_lat (링크 중간점 기준)"
    )


class CongestionRule(BaseModel):
    name: str
    time: str = Field(description='정체가 최대인 시간대 "HH:MM-HH:MM" (자정 넘김 가능)')
    select: LinkSelector = Field(default_factory=LinkSelector)
    speed_factor: float = Field(gt=0, le=1)

    @field_validator("time")
    @classmethod
    def _check_time(cls, v: str) -> str:
        m = _TIME_RANGE.match(v.strip())
        if not m:
            raise ValueError(f'time 형식은 "HH:MM-HH:MM" 이어야 한다: {v!r}')
        h1, m1, h2, m2 = map(int, m.groups())
        if not (0 <= h1 <= 24 and 0 <= h2 <= 24 and m1 < 60 and m2 < 60):
            raise ValueError(f"잘못된 시각: {v!r}")
        return v.strip()

    def window_minutes(self) -> tuple[int, int]:
        h1, m1, h2, m2 = map(int, _TIME_RANGE.match(self.time).groups())
        return h1 * 60 + m1, h2 * 60 + m2


class CongestionConfig(BaseModel):
    ramp_minutes: float = Field(10, ge=0, description="정체 시작 전/종료 후 서서히 변하는 시간")
    rules: list[CongestionRule] = Field(default_factory=list)


# ---------------------------------------------------------------------------
# GPS 노이즈
# ---------------------------------------------------------------------------


class NoiseParams(BaseModel):
    position_error_m: tuple[float, float] = (5, 15)  # 차량별 평균 위치 오차(기기 품질) 범위
    position_rho: float = Field(0.9, ge=0, lt=1, description="오차의 시간 상관(AR(1) 계수)")
    speed_sigma_kmh: float = Field(1.0, ge=0)
    heading_sigma_deg: float = Field(5.0, ge=0)
    low_speed_kmh: float = Field(5.0, ge=0, description="이 속도 미만이면 방향값을 신뢰할 수 없게 만든다")
    dropout_start_prob: float = Field(0.002, ge=0, le=1)
    dropout_duration_s: tuple[int, int] = (5, 30)
    delay_prob: float = Field(0.01, ge=0, le=1)
    delay_s: tuple[float, float] = (5, 120)

    @model_validator(mode="after")
    def _check_ranges(self) -> "NoiseParams":
        for name in ("position_error_m", "dropout_duration_s", "delay_s"):
            lo, hi = getattr(self, name)
            if lo < 0 or hi < lo:
                raise ValueError(f"{name} 는 0 <= 최소 <= 최대 여야 한다: {(lo, hi)}")
        return self


NOISE_PRESETS: dict[str, dict] = {
    "none": dict(
        position_error_m=(0, 0), speed_sigma_kmh=0, heading_sigma_deg=0, low_speed_kmh=0,
        dropout_start_prob=0, delay_prob=0,
    ),
    "low": dict(position_error_m=(3, 6), dropout_start_prob=0.0005, delay_prob=0.002),
    "default": dict(),
    "high": dict(
        position_error_m=(10, 25), speed_sigma_kmh=2.0, heading_sigma_deg=10,
        dropout_start_prob=0.005, dropout_duration_s=(10, 60), delay_prob=0.05,
    ),
}


class NoiseConfig(BaseModel):
    preset: Literal["none", "low", "default", "high"] = "default"
    overrides: dict = Field(default_factory=dict)

    def resolve(self) -> NoiseParams:
        return NoiseParams(**{**NOISE_PRESETS[self.preset], **self.overrides})


# ---------------------------------------------------------------------------
# 출력 / 시각화
# ---------------------------------------------------------------------------


class OutputConfig(BaseModel):
    dir: Path = Path("data/output")
    sink: Literal["jsonl", "stdout", "http"] = "jsonl"
    http_url: str = "http://localhost:8080/api/v1/gps"
    http_batch_size: int = Field(100, ge=1, le=1000)  # 수집기 max-batch-size(1000) 이하
    http_api_key_env: str = Field("COLLECTOR_API_KEY", description="API 키를 읽을 환경변수 이름 (없으면 루트 .env)")
    http_timeout_s: float = Field(10.0, gt=0)
    http_retries: int = Field(5, ge=0)


class RenderConfig(BaseModel):
    sample_vehicles: int = Field(10, ge=0)
    output: Path = Path("data/output/map.html")


class Config(BaseModel):
    network: NetworkConfig = Field(default_factory=NetworkConfig)
    simulation: SimulationConfig = Field(default_factory=SimulationConfig)
    driver: DriverConfig = Field(default_factory=DriverConfig)
    trip: TripConfig = Field(default_factory=TripConfig)
    congestion: CongestionConfig = Field(default_factory=CongestionConfig)
    noise: NoiseConfig = Field(default_factory=NoiseConfig)
    output: OutputConfig = Field(default_factory=OutputConfig)
    render: RenderConfig = Field(default_factory=RenderConfig)


def load_config(path: Path | str | None = None) -> Config:
    """YAML 설정을 읽는다. path 가 없으면 기본값만 쓴다."""
    if path is None:
        return Config()
    with open(path, encoding="utf-8") as f:
        data = yaml.safe_load(f) or {}
    return Config.model_validate(data)
