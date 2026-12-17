"""시간대별 정체 규칙 → 링크별 속도 배율.

규칙 하나는 "어느 링크에서(select), 몇 시부터 몇 시까지(time), 속도를 몇 배로(speed_factor)".
time 은 정체가 가장 심한 구간이고, 그 앞뒤 ramp_minutes 동안 배율이 1 → speed_factor →
1 로 선형으로 변한다. 실제 정체도 갑자기 생기거나 사라지지 않으므로 계단식 변화를 피한다.
이렇게 해야 5분 집계값도 자연스럽게 내려갔다 올라오는 모양이 된다.

여러 규칙이 같은 링크에 겹치면 가장 낮은 배율(가장 심한 정체)을 쓴다.
"""

from __future__ import annotations

from dataclasses import dataclass
from datetime import datetime

from roadstream_sim.config import CongestionConfig, CongestionRule, LinkSelector
from roadstream_sim.network.model import Link

MINUTES_PER_DAY = 24 * 60


def matches(selector: LinkSelector, link: Link) -> bool:
    if selector.link_ids is not None and link.link_id not in selector.link_ids:
        return False
    if selector.highway is not None and link.highway not in selector.highway:
        return False
    if selector.name_contains is not None:
        name = link.name or ""
        if not any(token in name for token in selector.name_contains):
            return False
    if selector.bbox is not None:
        min_lon, min_lat, max_lon, max_lat = selector.bbox
        lon, lat = link.midpoint_lonlat()
        if not (min_lon <= lon <= max_lon and min_lat <= lat <= max_lat):
            return False
    return True


def _circular_distance_outside(m: float, start: float, end: float) -> float:
    """하루를 원으로 볼 때, 시각 m 이 [start, end] 구간 밖에서 구간까지 떨어진 분(min).
    구간 안이면 0. 자정을 넘는 구간(예: 23:00-01:00)도 처리한다."""
    length = (end - start) % MINUTES_PER_DAY
    rel = (m - start) % MINUTES_PER_DAY
    if rel <= length:
        return 0.0
    before = MINUTES_PER_DAY - rel  # 시작까지 남은 시간
    after = rel - length  # 종료 후 지난 시간
    return min(before, after)


def rule_factor(rule_window: tuple[int, int], speed_factor: float, ramp_min: float, minute_of_day: float) -> float:
    start, end = rule_window
    dist = _circular_distance_outside(minute_of_day, start, end)
    if dist == 0:
        return speed_factor
    if ramp_min <= 0 or dist >= ramp_min:
        return 1.0
    # 구간 경계에서 speed_factor, ramp 끝에서 1.0
    return speed_factor + (1.0 - speed_factor) * (dist / ramp_min)


@dataclass
class _CompiledRule:
    rule: CongestionRule
    window: tuple[int, int]
    link_ids: frozenset[str]


class CongestionModel:
    def __init__(self, cfg: CongestionConfig, links: dict[str, Link]):
        self.ramp = cfg.ramp_minutes
        self.rules = [
            _CompiledRule(r, r.window_minutes(), frozenset(lid for lid, lk in links.items() if matches(r.select, lk)))
            for r in cfg.rules
        ]
        self._rules_by_link: dict[str, list[_CompiledRule]] = {}
        for cr in self.rules:
            for lid in cr.link_ids:
                self._rules_by_link.setdefault(lid, []).append(cr)

    def factor(self, link_id: str, t: datetime) -> float:
        rules = self._rules_by_link.get(link_id)
        if not rules:
            return 1.0
        m = t.hour * 60 + t.minute + t.second / 60
        return min(rule_factor(cr.window, cr.rule.speed_factor, self.ramp, m) for cr in rules)

    def affected(self) -> dict[str, list[str]]:
        """규칙 이름 → 적용 링크 ID 목록 (시각화·로그용)."""
        return {cr.rule.name: sorted(cr.link_ids) for cr in self.rules}
