"""테스트 공용 도구: OSM 없이 쓰는 격자형 가상 도로망."""

from __future__ import annotations

import pytest

from roadstream_sim.network.model import Link, LocalProjection, RoadNetwork

LAT0, LON0 = 37.55, 126.92


def make_grid_network(
    n: int = 3,
    spacing_m: float = 300.0,
    speed_kmh: float = 50.0,
    highway: str = "secondary",
    signals: bool = False,
) -> RoadNetwork:
    """n×n 격자, 인접 노드 사이 양방향 링크. 노드 ID = 행*10 + 열 + 1."""
    proj = LocalProjection(LAT0, LON0)
    nodes = {}
    for r in range(n):
        for c in range(n):
            nodes[r * 10 + c + 1] = proj.to_lonlat(c * spacing_m, r * spacing_m)

    links = []
    for a, (lon_a, lat_a) in nodes.items():
        for b, (lon_b, lat_b) in nodes.items():
            ra, ca = divmod(a - 1, 10)
            rb, cb = divmod(b - 1, 10)
            if abs(ra - rb) + abs(ca - cb) != 1:
                continue
            links.append(
                Link(
                    link_id=f"{a}-{b}-0",
                    u=a,
                    v=b,
                    highway=highway,
                    name=f"테스트로{min(a, b)}",
                    length_m=spacing_m,
                    speed_limit_kmh=speed_kmh,
                    speed_limit_source="default",
                    oneway=False,
                    coords=[(lon_a, lat_a), (lon_b, lat_b)],
                    signal_offsets_m=[spacing_m] if signals else [],
                )
            )
    return RoadNetwork(links, nodes)


@pytest.fixture
def grid():
    return make_grid_network()
