"""도로망과 차량 궤적을 HTML 지도(folium/Leaflet)로 그린다.

레이어(오른쪽 위에서 켜고 끔)
  - 도로망: 등급별 색. 링크에 마우스를 올리면 ID·도로명·제한속도 등이 보인다.
  - 신호 위치: 차량이 적신호에서 멈출 수 있는 지점.
  - 정체 규칙: 규칙마다 적용 링크를 빨간 점선으로.
  - 차량별: 실제 궤적(선)과 노이즈가 섞인 GPS 점. 둘의 차이로 노이즈 정도를 눈으로 본다.
배경 지도 타일은 인터넷에서 받으므로 열 때 인터넷 연결이 필요하다.
"""

from __future__ import annotations

import json
import logging
from pathlib import Path

import folium

from roadstream_sim.config import Config
from roadstream_sim.network.model import RoadNetwork
from roadstream_sim.traffic.congestion import CongestionModel

log = logging.getLogger(__name__)

HIGHWAY_STYLE = {  # 등급: (색, 굵기)
    "motorway": ("#a93226", 5),
    "trunk": ("#c0392b", 5),
    "primary": ("#e67e22", 4),
    "secondary": ("#2e86c1", 3),
    "tertiary": ("#7f8c8d", 2),
}
LINK_STYLE = ("#8e44ad", 2)  # *_link (램프)
VEHICLE_COLORS = [  # 도로 등급 색(빨강·주황·파랑·회색·보라)과 겹치지 않게
    "#00a86b", "#e84393", "#111111", "#00cec9", "#f1c40f",
    "#6ab04c", "#fd79a8", "#535c68", "#7ed6df", "#badc58",
]


def _highway_style(highway: str) -> tuple[str, int]:
    if highway.endswith("_link"):
        return LINK_STYLE
    return HIGHWAY_STYLE.get(highway, ("#95a5a6", 2))


def _read_tracks(out_dir: Path, vehicle_ids: set[str]) -> tuple[dict, dict]:
    """표본 차량의 정답 궤적과 GPS 점을 읽는다 (큰 파일을 한 줄씩 훑는다)."""
    truth: dict[str, list] = {v: [] for v in vehicle_ids}
    gps: dict[str, list] = {v: [] for v in vehicle_ids}
    with open(out_dir / "truth.jsonl", encoding="utf-8") as f:
        for line in f:
            r = json.loads(line)
            if r["vehicle_id"] in vehicle_ids:
                truth[r["vehicle_id"]].append((r["ts"], r["true_lon"], r["true_lat"]))
    with open(out_dir / "gps.jsonl", encoding="utf-8") as f:
        for line in f:
            r = json.loads(line)
            if r["vehicle_id"] in vehicle_ids:
                gps[r["vehicle_id"]].append((r["ts"], r["lon"], r["lat"]))
    for v in vehicle_ids:
        truth[v].sort()
        gps[v].sort()  # 지연 도착분도 측정 시각 순으로
    return truth, gps


def _legend_html(meta: dict | None) -> str:
    rows = "".join(
        f'<div><span style="display:inline-block;width:22px;height:{w}px;background:{c};'
        f'vertical-align:middle;margin-right:6px"></span>{name}</div>'
        for name, (c, w) in [
            ("도시고속도로(trunk)", HIGHWAY_STYLE["trunk"]),
            ("주간선(primary)", HIGHWAY_STYLE["primary"]),
            ("보조간선(secondary)", HIGHWAY_STYLE["secondary"]),
            ("집산(tertiary)", HIGHWAY_STYLE["tertiary"]),
            ("램프(*_link)", LINK_STYLE),
        ]
    )
    info = ""
    if meta:
        s, c = meta["stats"], meta["config"]
        info = (
            f'<hr style="margin:6px 0"><div>{s["sim_start"][:16].replace("T", " ")} ~ {s["sim_end"][11:16]}</div>'
            f'<div>차량 {s["vehicles"]}대 · 노이즈 {c["noise"]["preset"]} · seed {c["simulation"]["seed"]}</div>'
            f'<div>GPS {s["gps_records"]:,}건 (끊김 {s["dropped"]:,} · 지연 {s["delayed"]:,})</div>'
        )
    return (
        '<div style="position:fixed;bottom:24px;left:12px;z-index:9999;background:white;'
        'padding:8px 12px;border-radius:6px;box-shadow:0 1px 4px rgba(0,0,0,.3);font:12px sans-serif">'
        f'<b>RoadStream 시뮬레이터</b>{rows}'
        '<div style="margin-top:4px"><span style="color:#e74c3c">┅</span> 정체 규칙 구간 · 선=실제 궤적, 점=GPS</div>'
        f"{info}</div>"
    )


def render_map(cfg: Config) -> Path:
    net = RoadNetwork.load(cfg.network.dir)
    out_dir = Path(cfg.output.dir)
    min_lon, min_lat, max_lon, max_lat = net.bounds
    fmap = folium.Map(
        location=[(min_lat + max_lat) / 2, (min_lon + max_lon) / 2],
        zoom_start=14,
        tiles="OpenStreetMap",
        prefer_canvas=True,
    )

    # --- 도로망
    links_fc = {"type": "FeatureCollection", "features": [lk.to_feature() for lk in net.links.values()]}
    for ft in links_fc["features"]:
        ft["properties"]["signals"] = len(ft["properties"].pop("signal_offsets_m"))
        ft["properties"].pop("osm_way_ids")
    folium.GeoJson(
        links_fc,
        name=f"도로망 (링크 {len(net.links)}개)",
        style_function=lambda ft: {
            "color": _highway_style(ft["properties"]["highway"])[0],
            "weight": _highway_style(ft["properties"]["highway"])[1],
            "opacity": 0.45,  # 차량 궤적이 잘 보이도록 흐리게
        },
        highlight_function=lambda ft: {"weight": 8, "opacity": 1},
        tooltip=folium.GeoJsonTooltip(
            fields=["link_id", "name", "highway", "speed_limit_kmh", "speed_limit_source", "length_m", "signals"],
            aliases=["링크 ID", "도로명", "등급", "제한속도(km/h)", "제한속도 출처", "길이(m)", "신호 수"],
        ),
    ).add_to(fmap)

    # --- 신호 위치
    signals = folium.FeatureGroup(name="신호 위치", show=False)
    for lk in net.links.values():
        for off in lk.signal_offsets_m:
            x, y, _ = lk.point_at(off)
            lon, lat = net.proj.to_lonlat(x, y)
            folium.CircleMarker([lat, lon], radius=3, color="#27ae60", fill=True, fill_opacity=0.9, weight=1).add_to(signals)
    signals.add_to(fmap)

    # --- 정체 규칙
    congestion = CongestionModel(cfg.congestion, net.links)
    for compiled in congestion.rules:
        rule = compiled.rule
        feats = [net.links[lid].to_feature() for lid in sorted(compiled.link_ids)]
        if not feats:
            continue
        label = f"정체: {rule.name} ({rule.time}, ×{rule.speed_factor})"
        folium.GeoJson(
            {"type": "FeatureCollection", "features": feats},
            name=label,
            style_function=lambda ft: {"color": "#e74c3c", "weight": 8, "opacity": 0.45, "dashArray": "6 6"},
            tooltip=label,
            show=False,
        ).add_to(fmap)

    # --- 표본 차량 궤적
    meta = None
    if (out_dir / "run_meta.json").exists():
        meta = json.loads((out_dir / "run_meta.json").read_text(encoding="utf-8"))
    k = cfg.render.sample_vehicles
    if k > 0 and (out_dir / "truth.jsonl").exists():
        n_vehicles = meta["stats"]["vehicles"] if meta else k
        ids = [f"V{i + 1:04d}" for i in range(min(k, n_vehicles))]
        truth, gps = _read_tracks(out_dir, set(ids))
        for i, vid in enumerate(ids):
            color = VEHICLE_COLORS[i % len(VEHICLE_COLORS)]
            group = folium.FeatureGroup(name=f"차량 {vid} (GPS {len(gps[vid]):,}점)", show=i < 3)
            if truth[vid]:
                folium.PolyLine(
                    [(lat, lon) for _, lon, lat in truth[vid]], color=color, weight=3, opacity=1.0,
                    tooltip=f"{vid} 실제 궤적",
                ).add_to(group)
            if gps[vid]:
                folium.GeoJson(
                    {
                        "type": "Feature",
                        "geometry": {"type": "MultiPoint", "coordinates": [[lon, lat] for _, lon, lat in gps[vid]]},
                        "properties": {},
                    },
                    marker=folium.CircleMarker(radius=2.5, color="white", fill=True, fill_color=color, fill_opacity=0.9, weight=0.5),
                    tooltip=f"{vid} GPS",
                ).add_to(group)
            group.add_to(fmap)
    elif k > 0:
        log.warning("%s 에 run 결과가 없어 도로망만 그린다", out_dir)

    folium.LayerControl(collapsed=False).add_to(fmap)
    fmap.get_root().html.add_child(folium.Element(_legend_html(meta)))

    path = Path(cfg.render.output)
    path.parent.mkdir(parents=True, exist_ok=True)
    fmap.save(str(path))
    return path
