"""OSM 에서 도로망을 받아 링크 테이블(links.geojson)과 노드(nodes.geojson)로 저장한다.

처리 순서
1. Overpass API 로 마포구 경계 안의 자동차 도로를 받는다 (단순화 전 원본 그래프).
2. 원본 그래프에서 신호등 노드(highway=traffic_signals)를 모아 둔다.
   단순화하면 링크 중간의 신호등 노드가 사라지기 때문에 그 전에 챙긴다.
3. 단순화: 교차로가 아닌 중간 노드를 없애 '교차로 → 교차로' 단위 링크로 합친다.
4. 가장 큰 강연결 요소만 남긴다 (어느 노드에서든 다른 모든 노드로 갈 수 있는 부분).
5. 각 링크에 제한속도(OSM 또는 등급 기본값), 링크 위 신호등 위치를 붙여 저장한다.
"""

from __future__ import annotations

import json
import logging
import math
from collections import Counter
from pathlib import Path

import osmnx as ox
from shapely.geometry import LineString, Point
from shapely.strtree import STRtree

from roadstream_sim.config import NetworkConfig
from roadstream_sim.network.model import Link, LocalProjection, write_geojson
from roadstream_sim.network.speed_limit import normalize_highway, resolve_speed_limit

log = logging.getLogger(__name__)

SIGNAL_ON_LINK_TOL_M = 0.5  # 신호등 노드가 링크 위에 있다고 볼 거리
SIGNAL_MERGE_M = 30.0  # 이 거리 안의 신호등은 한 교차로의 것으로 보고 하나로 합친다


def make_link_id(u: int, v: int, key: int) -> str:
    """OSM 노드 ID 기반 링크 ID. 같은 OSM 데이터면 다시 빌드해도 같은 ID 가 나온다."""
    return f"{u}-{v}-{key}"


def _overpass_filter(highways: list[str]) -> str:
    classes = "|".join(highways)
    return (
        f'["highway"~"^({classes})$"]'
        '["area"!~"yes"]["access"!~"private|no"]["motor_vehicle"!~"no"]'
    )


def _clean_name(value) -> str | None:
    if value is None or (isinstance(value, float) and math.isnan(value)):
        return None
    if isinstance(value, (list, tuple)):
        return " / ".join(dict.fromkeys(str(v) for v in value))
    return str(value)


def _as_int_list(value) -> list[int]:
    if isinstance(value, (list, tuple)):
        return [int(v) for v in value]
    return [int(value)]


def _merge_close(offsets: list[float], merge_m: float) -> list[float]:
    """가까운 신호등은 진행 방향에서 먼저 만나는 것 하나만 남긴다 (정지선은 교차로 앞)."""
    merged: list[float] = []
    for off in sorted(offsets):
        if not merged or off - merged[-1] > merge_m:
            merged.append(off)
    return merged


def attach_signals(links: list[Link], signal_xy: list[tuple[float, float]]) -> None:
    """각 링크 위에 놓인 신호등의 위치(링크 시작부터 거리)를 채운다.

    링크 시작점(offset≈0)의 신호등은 이전 링크의 끝 신호등과 같은 것이므로 제외한다.
    """
    if not signal_xy:
        return
    points = [Point(x, y) for x, y in signal_xy]
    tree = STRtree(points)
    for lk in links:
        line = LineString(lk.xy)
        idx = tree.query(line, predicate="dwithin", distance=SIGNAL_ON_LINK_TOL_M)
        offsets = [line.project(points[i]) for i in idx]
        offsets = [o for o in offsets if o > 1.0]
        lk.signal_offsets_m = _merge_close(offsets, SIGNAL_MERGE_M)


SIGNALIZED_CLASSES = {"primary", "secondary", "tertiary", "unclassified", "residential"}


def assume_intersection_signals(links: list[Link]) -> int:
    """일반도로 교차로 끝에 신호등이 있다고 가정해 추가한다. 추가한 링크 수를 돌려준다.

    한국 OSM 은 신호등 태그가 드물어서(마포구 간선도로 기준 71개) 그대로 쓰면 신호 대기가
    거의 재현되지 않는다. 그래서 다음 조건을 만족하는 링크 끝 노드를 신호 교차로로 본다.
      - 링크가 일반도로 등급(primary/secondary/tertiary 등, 램프 제외)이다.
      - 끝 노드에 서로 다른 이웃 노드가 3개 이상 연결된다(= 교차로).
      - 그 노드에 이 링크 말고도 일반도로 등급 링크가 붙어 있다(램프 합류점은 제외).
    도시고속도로(motorway/trunk)와 램프는 신호가 없으므로 제외한다.
    """
    neighbors: dict[int, set[int]] = {}
    general_links_at: dict[int, set[str]] = {}
    for lk in links:
        neighbors.setdefault(lk.u, set()).add(lk.v)
        neighbors.setdefault(lk.v, set()).add(lk.u)
        if lk.highway in SIGNALIZED_CLASSES:
            general_links_at.setdefault(lk.u, set()).add(lk.link_id)
            general_links_at.setdefault(lk.v, set()).add(lk.link_id)

    added = 0
    for lk in links:
        if lk.highway not in SIGNALIZED_CLASSES:
            continue
        node = lk.v
        if len(neighbors.get(node, ())) < 3:
            continue
        if len(general_links_at.get(node, set()) - {lk.link_id}) < 1:
            continue
        end = lk.length_xy
        if lk.signal_offsets_m and end - lk.signal_offsets_m[-1] <= SIGNAL_MERGE_M:
            continue  # OSM 신호등이 이미 끝 근처에 있음
        lk.signal_offsets_m = lk.signal_offsets_m + [end]
        added += 1
    return added


def build_network(cfg: NetworkConfig) -> dict:
    ox.settings.use_cache = True
    ox.settings.cache_folder = str(cfg.cache_dir)
    ox.settings.log_console = False

    log.info("OSM 도로망 다운로드: %s", cfg.place)
    g_raw = ox.graph_from_place(
        cfg.place,
        network_type="drive",
        simplify=False,
        retain_all=False,
        truncate_by_edge=True,
        custom_filter=_overpass_filter(cfg.highway_include),
    )
    signal_lonlat = [
        (d["x"], d["y"]) for _, d in g_raw.nodes(data=True) if d.get("highway") == "traffic_signals"
    ]

    g = ox.simplify_graph(g_raw)
    g = ox.truncate.largest_component(g, strongly=True)
    nodes_gdf, edges_gdf = ox.graph_to_gdfs(g, fill_edge_geometry=True)

    links: list[Link] = []
    for (u, v, key), row in edges_gdf.iterrows():
        highway = normalize_highway(row.get("highway"), cfg.highway_include)
        speed, source = resolve_speed_limit(
            row.get("maxspeed"), highway, cfg.default_speed_kmh, cfg.fallback_speed_kmh
        )
        links.append(
            Link(
                link_id=make_link_id(int(u), int(v), int(key)),
                u=int(u),
                v=int(v),
                highway=highway,
                name=_clean_name(row.get("name")),
                length_m=float(row["length"]),
                speed_limit_kmh=speed,
                speed_limit_source=source,
                oneway=bool(row.get("oneway", False)),
                coords=[(round(x, 7), round(y, 7)) for x, y in row["geometry"].coords],
                osm_way_ids=_as_int_list(row["osmid"]),
            )
        )

    # 신호등 위치는 평면좌표에서 계산
    lons = [c[0] for lk in links for c in lk.coords]
    lats = [c[1] for lk in links for c in lk.coords]
    proj = LocalProjection((min(lats) + max(lats)) / 2, (min(lons) + max(lons)) / 2)
    for lk in links:
        lk.attach_projection(proj)
    attach_signals(links, [proj.to_xy(lon, lat) for lon, lat in signal_lonlat])
    links_with_osm_signal = sum(1 for lk in links if lk.signal_offsets_m)
    assumed = assume_intersection_signals(links) if cfg.assume_intersection_signals else 0

    out = Path(cfg.dir)
    write_geojson(out / "links.geojson", [lk.to_feature() for lk in links])
    write_geojson(
        out / "nodes.geojson",
        [
            {
                "type": "Feature",
                "geometry": {"type": "Point", "coordinates": [round(r.x, 7), round(r.y, 7)]},
                "properties": {"node_id": int(nid), "traffic_signals": r.get("highway") == "traffic_signals"},
            }
            for nid, r in nodes_gdf.iterrows()
        ],
    )

    stats = {
        "place": cfg.place,
        "highway_include": cfg.highway_include,
        "nodes": len(nodes_gdf),
        "links": len(links),
        "total_length_km": round(sum(lk.length_m for lk in links) / 1000, 1),
        "links_by_highway": dict(Counter(lk.highway for lk in links).most_common()),
        "speed_limit_source": dict(Counter(lk.speed_limit_source for lk in links)),
        "signals_osm": len(signal_lonlat),
        "links_with_osm_signal": links_with_osm_signal,
        "links_with_assumed_signal": assumed,
        "links_with_signal": sum(1 for lk in links if lk.signal_offsets_m),
        "link_length_m": _quantiles([lk.length_m for lk in links]),
    }
    with open(out / "network_meta.json", "w", encoding="utf-8") as f:
        json.dump(stats, f, ensure_ascii=False, indent=2)
    return stats


def _quantiles(values: list[float]) -> dict:
    s = sorted(values)
    pick = lambda q: round(s[min(int(q * len(s)), len(s) - 1)], 1)  # noqa: E731
    return {"min": round(s[0], 1), "p50": pick(0.5), "p90": pick(0.9), "max": round(s[-1], 1)}
