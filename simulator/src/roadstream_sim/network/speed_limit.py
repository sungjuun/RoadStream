"""OSM maxspeed 태그 해석과 도로 등급 정리.

OSM 의 maxspeed 는 자유 입력에 가까워서 "50", "60 mph", "30;50" 처럼 형태가 다양하고,
osmnx 가 여러 OSM way 를 한 링크로 합치면 ["50", "60"] 같은 목록이 되기도 한다.
여기서는 그런 값을 km/h 숫자 하나로 정리하고, 해석할 수 없으면 등급별 기본값을 쓴다.
"""

from __future__ import annotations

import math
import re
from collections.abc import Iterable, Mapping

_MPH_TO_KMH = 1.609344
_NUMBER = re.compile(r"^\s*(\d+(?:\.\d+)?)\s*(mph|km/h|kmh|kph)?\s*$", re.IGNORECASE)


def _is_missing(value) -> bool:
    if value is None:
        return True
    if isinstance(value, float) and math.isnan(value):
        return True
    return False


def parse_maxspeed(value) -> float | None:
    """maxspeed 값을 km/h 로 바꾼다. 해석할 수 없으면 None.

    여러 값(목록 또는 "a;b")이 있으면 가장 낮은 값을 쓴다. 한 링크 안에서 제한속도가
    바뀌는 경우, 보수적으로 낮은 쪽을 대표값으로 두는 편이 과속 시뮬레이션을 막는다.
    """
    if _is_missing(value):
        return None
    if isinstance(value, (int, float)):
        return float(value) if value > 0 else None
    if isinstance(value, (list, tuple, set)):
        parsed = [p for p in (parse_maxspeed(v) for v in value) if p is not None]
        return min(parsed) if parsed else None

    text = str(value)
    parts = [p for p in re.split(r"[;|,]", text) if p.strip()]
    if len(parts) > 1:
        return parse_maxspeed(parts)

    m = _NUMBER.match(text)
    if not m:
        return None  # "none", "signals", "walk", "KR:urban" 등
    speed = float(m.group(1))
    if m.group(2) and m.group(2).lower() == "mph":
        speed *= _MPH_TO_KMH
    return round(speed, 1) if speed > 0 else None


def normalize_highway(value, priority: Iterable[str]) -> str:
    """병합된 링크의 등급 목록에서 대표 등급 하나를 고른다 (priority 앞쪽이 우선)."""
    if _is_missing(value):
        return "unclassified"
    if isinstance(value, (list, tuple, set)):
        values = [str(v) for v in value]
        for cls in priority:
            if cls in values:
                return cls
        return sorted(values)[0]
    return str(value)


def resolve_speed_limit(
    maxspeed,
    highway: str,
    defaults: Mapping[str, float],
    fallback: float,
) -> tuple[float, str]:
    """(제한속도 km/h, 출처) 를 돌려준다. 출처는 'osm' 또는 'default'."""
    parsed = parse_maxspeed(maxspeed)
    if parsed is not None:
        return parsed, "osm"
    return float(defaults.get(highway, fallback)), "default"
