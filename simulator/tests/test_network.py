import json
import math

import pytest

from conftest import make_grid_network
from roadstream_sim.config import DEFAULT_HIGHWAY_INCLUDE, DEFAULT_SPEED_BY_HIGHWAY
from roadstream_sim.network.build import _merge_close, assume_intersection_signals, attach_signals
from roadstream_sim.network.model import Link, LocalProjection, RoadNetwork, bearing_deg, write_geojson
from roadstream_sim.network.speed_limit import normalize_highway, parse_maxspeed, resolve_speed_limit


# ------------------------------------------------------------------ maxspeed


@pytest.mark.parametrize(
    "raw, expected",
    [
        ("50", 50.0),
        ("60 km/h", 60.0),
        ("30 mph", 48.3),
        ("30;50", 30.0),
        (["50", "60"], 50.0),
        (["none", "40"], 40.0),
        (70, 70.0),
        ("none", None),
        ("signals", None),
        ("KR:urban", None),
        ("", None),
        (None, None),
        (float("nan"), None),
        ("0", None),
    ],
)
def test_parse_maxspeed(raw, expected):
    assert parse_maxspeed(raw) == expected


def test_resolve_speed_limit_uses_osm_then_default():
    assert resolve_speed_limit("60", "secondary", DEFAULT_SPEED_BY_HIGHWAY, 50) == (60.0, "osm")
    assert resolve_speed_limit(None, "trunk", DEFAULT_SPEED_BY_HIGHWAY, 50) == (80.0, "default")
    assert resolve_speed_limit("none", "unknown_class", DEFAULT_SPEED_BY_HIGHWAY, 45) == (45.0, "default")


def test_normalize_highway_picks_most_important():
    assert normalize_highway(["tertiary", "primary"], DEFAULT_HIGHWAY_INCLUDE) == "primary"
    assert normalize_highway("secondary", DEFAULT_HIGHWAY_INCLUDE) == "secondary"
    assert normalize_highway(float("nan"), DEFAULT_HIGHWAY_INCLUDE) == "unclassified"


# ------------------------------------------------------------------ 좌표·기하


def test_projection_roundtrip_and_scale():
    proj = LocalProjection(37.55, 126.92)
    lon, lat = proj.to_lonlat(1000.0, -500.0)
    x, y = proj.to_xy(lon, lat)
    assert x == pytest.approx(1000.0, abs=1e-6)
    assert y == pytest.approx(-500.0, abs=1e-6)
    # 위도 0.01도 ≈ 1112m
    assert proj.to_xy(126.92, 37.56)[1] == pytest.approx(1111.95, rel=1e-3)


def test_bearing():
    assert bearing_deg(0, 1) == pytest.approx(0)
    assert bearing_deg(1, 0) == pytest.approx(90)
    assert bearing_deg(0, -1) == pytest.approx(180)
    assert bearing_deg(-1, 0) == pytest.approx(270)


def _l_shaped_link() -> Link:
    """동쪽 100m → 북쪽 100m 로 꺾이는 링크."""
    proj = LocalProjection(37.55, 126.92)
    coords = [proj.to_lonlat(0, 0), proj.to_lonlat(100, 0), proj.to_lonlat(100, 100)]
    lk = Link("1-2-0", 1, 2, "secondary", None, 200.0, 50, "default", True, coords)
    lk.attach_projection(proj)
    return lk


def test_point_at_interpolates_along_polyline():
    lk = _l_shaped_link()
    assert lk.length_xy == pytest.approx(200.0, abs=1e-6)
    x, y, h = lk.point_at(50)
    assert (x, y, h) == pytest.approx((50, 0, 90), abs=1e-6)
    x, y, h = lk.point_at(150)
    assert (x, y, h) == pytest.approx((100, 50, 0), abs=1e-6)
    # 범위를 벗어나면 양 끝으로 고정
    assert lk.point_at(-10)[:2] == pytest.approx((0, 0), abs=1e-6)
    assert lk.point_at(999)[:2] == pytest.approx((100, 100), abs=1e-6)


# ------------------------------------------------------------------ 신호등


def test_attach_signals_skips_start_and_merges_close_ones():
    lk = _l_shaped_link()
    # 시작점(제외), 40m, 55m(40m 와 합쳐짐), 끝점
    attach_signals([lk], [(0, 0), (40, 0), (55, 0), (100, 100), (500, 500)])
    assert lk.signal_offsets_m == pytest.approx([40, 200])


def test_merge_close():
    assert _merge_close([10, 20, 100, 125, 200], 30) == [10, 100, 200]


def test_assume_intersection_signals_only_at_general_road_intersections():
    net = make_grid_network(n=3)
    links = list(net.links.values())
    assume_intersection_signals(links)
    by_id = net.links
    # 2 → 1 : 노드 1(모서리)은 이웃이 2개뿐 → 신호 없음
    assert by_id["2-1-0"].signal_offsets_m == []
    # 1 → 2 : 노드 2(변 중앙)는 이웃 3개 → 신호 가정
    assert by_id["1-2-0"].signal_offsets_m == pytest.approx([300.0], abs=0.1)

    # 도시고속도로 등급이면 신호를 가정하지 않는다
    trunk = make_grid_network(n=3, highway="trunk")
    tl = list(trunk.links.values())
    assert assume_intersection_signals(tl) == 0


# ------------------------------------------------------------------ 경로·입출력


def test_shortest_path_on_grid(grid):
    route = grid.shortest_path(1, 23)  # (0,0) → (2,2): 4개 링크
    assert len(route) == 4
    assert grid.links[route[0]].u == 1
    assert grid.links[route[-1]].v == 23
    for a, b in zip(route, route[1:]):
        assert grid.links[a].v == grid.links[b].u
    assert grid.shortest_path(1, 999) is None


def test_geojson_roundtrip(tmp_path, grid):
    write_geojson(tmp_path / "links.geojson", [lk.to_feature() for lk in grid.links.values()])
    write_geojson(
        tmp_path / "nodes.geojson",
        [
            {"type": "Feature", "geometry": {"type": "Point", "coordinates": list(c)}, "properties": {"node_id": n}}
            for n, c in grid.nodes.items()
        ],
    )
    loaded = RoadNetwork.load(tmp_path)
    assert set(loaded.links) == set(grid.links)
    lk = loaded.links["1-2-0"]
    assert lk.length_xy == pytest.approx(300.0, rel=1e-3)
    assert math.isclose(lk.speed_limit_kmh, 50.0)
    data = json.loads((tmp_path / "links.geojson").read_text(encoding="utf-8"))
    assert data["features"][0]["geometry"]["type"] == "LineString"
