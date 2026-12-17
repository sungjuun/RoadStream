"""통행 생성: 출발지·목적지를 고르고 최단경로를 구한다."""

from __future__ import annotations

import numpy as np

from roadstream_sim.network.model import RoadNetwork


class TripPlanner:
    """도로망은 공유하고, 난수는 호출하는 차량의 것을 받는다(차량별 독립 난수 스트림)."""

    def __init__(self, net: RoadNetwork, min_trip_m: float, max_tries: int = 200):
        self.net = net
        self.min_trip_m = min_trip_m
        self.max_tries = max_tries
        self.nodes = sorted(net.graph.nodes)  # 정렬: seed 가 같으면 같은 선택이 나오도록

    def _random_node(self, rng: np.random.Generator) -> int:
        return self.nodes[int(rng.integers(len(self.nodes)))]

    def plan(self, rng: np.random.Generator, origin: int | None = None) -> list[str]:
        """링크 ID 목록으로 된 경로. origin 이 없으면 출발지도 무작위.

        직선거리 min_trip_m 이상인 목적지를 찾되, 시도의 후반부에는 거리 조건을 풀어
        작은 도로망에서도 항상 경로가 나오게 한다.
        """
        for attempt in range(self.max_tries):
            o = origin if origin is not None else self._random_node(rng)
            d = self._random_node(rng)
            if d == o:
                continue
            if attempt < self.max_tries // 2 and self.net.node_distance_m(o, d) < self.min_trip_m:
                continue
            route = self.net.shortest_path(o, d)
            if route:
                return route
        raise RuntimeError(f"{origin} 에서 출발하는 경로를 찾지 못했다")
