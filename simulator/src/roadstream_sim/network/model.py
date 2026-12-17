"""도로망 모델: 링크, 좌표 변환, 경로 탐색.

links.geojson 이 도로망의 단일 원천(source of truth)이다. 시뮬레이터는 이 파일만 읽어
경로 탐색용 그래프를 직접 만든다. 나중에 Java 맵매칭도 같은 파일(또는 같은 내용을 적재한
PostGIS 테이블)을 쓰므로 링크 정의가 한 군데로 모인다.
"""

from __future__ import annotations

import bisect
import json
import math
from dataclasses import dataclass, field
from pathlib import Path

import networkx as nx

EARTH_RADIUS_M = 6_371_008.8


class LocalProjection:
    """위경도 ↔ 지역 평면좌표(m) 변환 (등장방형 근사).

    마포구는 동서·남북 10km 남짓이라, 기준점에서 위도 1도 = 약 111km,
    경도 1도 = 111km × cos(기준위도) 로 펴서 계산해도 오차가 0.1% 미만이다.
    이동·노이즈 계산을 미터 단위 평면에서 하면 식이 단순해지고 빠르다.
    """

    def __init__(self, lat0: float, lon0: float):
        self.lat0 = lat0
        self.lon0 = lon0
        self._ky = math.radians(1) * EARTH_RADIUS_M
        self._kx = self._ky * math.cos(math.radians(lat0))

    def to_xy(self, lon: float, lat: float) -> tuple[float, float]:
        return (lon - self.lon0) * self._kx, (lat - self.lat0) * self._ky

    def to_lonlat(self, x: float, y: float) -> tuple[float, float]:
        return self.lon0 + x / self._kx, self.lat0 + y / self._ky


def bearing_deg(dx: float, dy: float) -> float:
    """평면 벡터의 방위각(북=0, 시계방향, 0~360)."""
    return math.degrees(math.atan2(dx, dy)) % 360.0


@dataclass
class Link:
    link_id: str
    u: int
    v: int
    highway: str
    name: str | None
    length_m: float  # osmnx 가 계산한 측지 길이 (링크 테이블 값)
    speed_limit_kmh: float
    speed_limit_source: str
    oneway: bool
    coords: list[tuple[float, float]]  # (lon, lat)
    signal_offsets_m: list[float] = field(default_factory=list)
    osm_way_ids: list[int] = field(default_factory=list)

    # 지역 평면좌표 (attach_projection 이후 채워짐)
    xy: list[tuple[float, float]] = field(default_factory=list, repr=False)
    cum: list[float] = field(default_factory=list, repr=False)

    def attach_projection(self, proj: LocalProjection) -> None:
        self.xy = [proj.to_xy(lon, lat) for lon, lat in self.coords]
        self.cum = [0.0]
        for (x1, y1), (x2, y2) in zip(self.xy, self.xy[1:]):
            self.cum.append(self.cum[-1] + math.hypot(x2 - x1, y2 - y1))
        # 저장 시 0.1m 반올림 때문에 끝 신호가 링크 길이를 살짝 넘을 수 있어 잘라 둔다
        self.signal_offsets_m = [min(s, self.cum[-1]) for s in self.signal_offsets_m]

    @property
    def length_xy(self) -> float:
        """평면좌표 기준 길이. 이동 계산은 이 값을 쓴다(측지 길이와 0.1% 이내 차이)."""
        return self.cum[-1]

    def point_at(self, offset: float) -> tuple[float, float, float]:
        """링크 시작에서 offset(m) 떨어진 지점의 (x, y, 방위각)."""
        offset = min(max(offset, 0.0), self.length_xy)
        i = bisect.bisect_right(self.cum, offset) - 1
        i = min(max(i, 0), len(self.xy) - 2)
        seg = self.cum[i + 1] - self.cum[i]
        (x1, y1), (x2, y2) = self.xy[i], self.xy[i + 1]
        t = 0.0 if seg == 0 else (offset - self.cum[i]) / seg
        return x1 + (x2 - x1) * t, y1 + (y2 - y1) * t, bearing_deg(x2 - x1, y2 - y1)

    def midpoint_lonlat(self) -> tuple[float, float]:
        lons = [c[0] for c in self.coords]
        lats = [c[1] for c in self.coords]
        return (min(lons) + max(lons)) / 2, (min(lats) + max(lats)) / 2

    @property
    def free_flow_time_s(self) -> float:
        return self.length_m / (self.speed_limit_kmh / 3.6)

    def to_feature(self) -> dict:
        return {
            "type": "Feature",
            "geometry": {"type": "LineString", "coordinates": [list(c) for c in self.coords]},
            "properties": {
                "link_id": self.link_id,
                "u": self.u,
                "v": self.v,
                "highway": self.highway,
                "name": self.name,
                "length_m": round(self.length_m, 2),
                "speed_limit_kmh": self.speed_limit_kmh,
                "speed_limit_source": self.speed_limit_source,
                "oneway": self.oneway,
                "signal_offsets_m": [round(s, 1) for s in self.signal_offsets_m],
                "osm_way_ids": self.osm_way_ids,
            },
        }

    @classmethod
    def from_feature(cls, feat: dict) -> "Link":
        p = feat["properties"]
        return cls(
            link_id=p["link_id"],
            u=int(p["u"]),
            v=int(p["v"]),
            highway=p["highway"],
            name=p.get("name"),
            length_m=float(p["length_m"]),
            speed_limit_kmh=float(p["speed_limit_kmh"]),
            speed_limit_source=p["speed_limit_source"],
            oneway=bool(p["oneway"]),
            coords=[tuple(c) for c in feat["geometry"]["coordinates"]],
            signal_offsets_m=list(p.get("signal_offsets_m") or []),
            osm_way_ids=list(p.get("osm_way_ids") or []),
        )


class RoadNetwork:
    """링크 집합 + 경로 탐색 그래프."""

    def __init__(self, links: list[Link], nodes: dict[int, tuple[float, float]]):
        if not links:
            raise ValueError("링크가 비어 있다")
        self.links: dict[str, Link] = {lk.link_id: lk for lk in links}
        self.nodes = nodes  # node_id -> (lon, lat)

        lons = [c[0] for lk in links for c in lk.coords]
        lats = [c[1] for lk in links for c in lk.coords]
        self.bounds = (min(lons), min(lats), max(lons), max(lats))
        self.proj = LocalProjection((self.bounds[1] + self.bounds[3]) / 2, (self.bounds[0] + self.bounds[2]) / 2)
        for lk in links:
            lk.attach_projection(self.proj)

        self.graph = nx.MultiDiGraph()
        for lk in links:
            self.graph.add_edge(lk.u, lk.v, key=lk.link_id, link_id=lk.link_id, travel_time=lk.free_flow_time_s)

    # ------------------------------------------------------------------ 경로

    def shortest_path(self, orig: int, dest: int) -> list[str] | None:
        """자유 흐름 통행시간 기준 최단경로를 링크 ID 목록으로. 없으면 None."""
        try:
            nodes = nx.shortest_path(self.graph, orig, dest, weight="travel_time")
        except (nx.NetworkXNoPath, nx.NodeNotFound):
            return None
        route = []
        for a, b in zip(nodes, nodes[1:]):
            # 같은 두 노드 사이에 평행 링크가 있으면 가장 빠른 것
            edges = self.graph.get_edge_data(a, b)
            best = min(edges.values(), key=lambda d: d["travel_time"])
            route.append(best["link_id"])
        return route

    def node_distance_m(self, a: int, b: int) -> float:
        xa, ya = self.proj.to_xy(*self.nodes[a])
        xb, yb = self.proj.to_xy(*self.nodes[b])
        return math.hypot(xb - xa, yb - ya)

    # ------------------------------------------------------------------ 입출력

    @classmethod
    def load(cls, directory: Path | str) -> "RoadNetwork":
        directory = Path(directory)
        links_path = directory / "links.geojson"
        if not links_path.exists():
            raise FileNotFoundError(f"{links_path} 가 없다. 먼저 build-network 를 실행한다.")
        with open(links_path, encoding="utf-8") as f:
            links = [Link.from_feature(ft) for ft in json.load(f)["features"]]
        with open(directory / "nodes.geojson", encoding="utf-8") as f:
            nodes = {
                int(ft["properties"]["node_id"]): tuple(ft["geometry"]["coordinates"])
                for ft in json.load(f)["features"]
            }
        return cls(links, nodes)


def write_geojson(path: Path, features: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8") as f:
        json.dump({"type": "FeatureCollection", "features": features}, f, ensure_ascii=False)
