from datetime import datetime, timedelta, timezone

import pytest

from conftest import make_grid_network
from roadstream_sim.config import CongestionConfig, CongestionRule, LinkSelector
from roadstream_sim.traffic.congestion import CongestionModel, matches, rule_factor

KST = timezone(timedelta(hours=9))


def at(hh: int, mm: int, ss: int = 0) -> datetime:
    return datetime(2026, 12, 17, hh, mm, ss, tzinfo=KST)


# ------------------------------------------------------------------ 시간창


@pytest.mark.parametrize(
    "minute, expected",
    [
        (7 * 60 + 30, 0.3),  # 시작 시각: 최대 정체
        (8 * 60, 0.3),  # 구간 중간
        (9 * 60, 0.3),  # 종료 시각
        (7 * 60 + 25, 0.65),  # 시작 5분 전: ramp 절반
        (9 * 60 + 5, 0.65),  # 종료 5분 후: ramp 절반
        (7 * 60 + 20, 1.0),  # ramp 시작점
        (12 * 60, 1.0),  # 무관한 시각
    ],
)
def test_rule_factor_with_ramp(minute, expected):
    assert rule_factor((450, 540), 0.3, 10, minute) == pytest.approx(expected)


def test_rule_factor_crossing_midnight():
    window = (23 * 60, 1 * 60)  # 23:00-01:00
    assert rule_factor(window, 0.5, 10, 23 * 60 + 30) == pytest.approx(0.5)
    assert rule_factor(window, 0.5, 10, 30) == pytest.approx(0.5)
    assert rule_factor(window, 0.5, 10, 22 * 60 + 55) == pytest.approx(0.75)
    assert rule_factor(window, 0.5, 10, 12 * 60) == pytest.approx(1.0)


def test_rule_factor_without_ramp_is_step():
    assert rule_factor((450, 540), 0.3, 0, 449.9) == 1.0
    assert rule_factor((450, 540), 0.3, 0, 450) == 0.3


def test_invalid_time_format_rejected():
    with pytest.raises(ValueError):
        CongestionRule(name="x", time="7:30~9:00", speed_factor=0.5)
    with pytest.raises(ValueError):
        CongestionRule(name="x", time="07:30-09:00", speed_factor=0)


# ------------------------------------------------------------------ 링크 선택


def test_selector_and_or_semantics():
    net = make_grid_network()
    lk = net.links["1-2-0"]  # name 테스트로1, secondary
    assert matches(LinkSelector(), lk)  # 조건 없음 = 전체
    assert matches(LinkSelector(name_contains=["없는길", "테스트로1"]), lk)  # 항목 안 OR
    assert not matches(LinkSelector(name_contains=["테스트로1"], highway=["trunk"]), lk)  # 항목 간 AND
    assert matches(LinkSelector(link_ids=["1-2-0"], highway=["secondary"]), lk)
    lon, lat = lk.midpoint_lonlat()
    assert matches(LinkSelector(bbox=(lon - 0.001, lat - 0.001, lon + 0.001, lat + 0.001)), lk)
    assert not matches(LinkSelector(bbox=(0, 0, 1, 1)), lk)


def test_model_applies_lowest_factor_and_only_to_selected_links():
    net = make_grid_network()
    cfg = CongestionConfig(
        ramp_minutes=10,
        rules=[
            CongestionRule(name="A", time="07:30-09:00", select=LinkSelector(link_ids=["1-2-0", "2-3-0"]), speed_factor=0.5),
            CongestionRule(name="B", time="08:00-08:30", select=LinkSelector(link_ids=["1-2-0"]), speed_factor=0.2),
        ],
    )
    model = CongestionModel(cfg, net.links)
    assert model.factor("1-2-0", at(7, 45)) == pytest.approx(0.5)
    assert model.factor("1-2-0", at(8, 15)) == pytest.approx(0.2)  # 겹치면 최솟값
    assert model.factor("2-3-0", at(8, 15)) == pytest.approx(0.5)
    assert model.factor("2-1-0", at(8, 15)) == 1.0  # 반대 방향은 별개 링크
    assert model.factor("1-2-0", at(14, 0)) == 1.0
    assert model.affected() == {"A": ["1-2-0", "2-3-0"], "B": ["1-2-0"]}
