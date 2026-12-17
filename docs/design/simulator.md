# 시뮬레이터 설계

1주차 목표: "도로망 준비 + 가상 차량 시뮬레이터". 실행 방법·설정·데이터 형식은
[simulator/README.md](../../simulator/README.md), 개별 선택의 이유는 [decisions/](../decisions/) 참고.

## 흐름

```
build-network                     run                                         render
─────────────                     ───                                         ──────
Overpass(OSM) ─▶ 원본 그래프      links.geojson ─▶ RoadNetwork(경로 그래프)      links + truth + gps
   │ 신호 노드 수집                    │                                         ─▶ map.html
   ▼                                  ▼
단순화 → 최대 강연결 요소          Vehicle × N ──step(t)──▶ TruthState ──▶ truth.jsonl
   │ 제한속도·신호 위치               ▲  │                        │
   ▼                                 │  │                        ▼
links.geojson / nodes.geojson   TripPlanner  CongestionModel   GpsNoiseModel ──▶ Sink(gps.jsonl | stdout | http)
                                                                (지연분은 도착 시각 힙 경유)
```

## 핵심 모델

| 구성 | 모델 | 위치 |
|---|---|---|
| 링크 | 단순화 방향 그래프의 엣지, ID `"{u}-{v}-{key}"` | `network/build.py` · ADR 0001 |
| 좌표 | 지역 등장방형 근사(위경도 → m 평면). 마포구 범위에서 오차 0.1% 미만 | `network/model.py` |
| 경로 | 자유 흐름 통행시간 최단경로(Dijkstra). 도착하면 그 노드에서 새 목적지 | `vehicle/trip.py` |
| 속도 | 목표 = 제한속도 × 운전자 성향(0.8~1.05) × 정체 배율 + AR(1) 흔들림, 가감속 한계로 추종 | `vehicle/motion.py` |
| 신호 | 링크 진입 시 신호별 적신호 여부 결정, √(2·b·d) 로 감속해 정지선에서 대기 | `vehicle/motion.py` · ADR 0003 |
| 정체 | 시간대·링크 조건 규칙, 앞뒤 ramp 선형 변화, 겹치면 최솟값 | `traffic/congestion.py` |
| 노이즈 | AR(1) 위치 오차, 속도·방향 오차, 끊김, 지연 | `gps/noise.py` · ADR 0004 |
| 시간·난수 | 가상 시계, 예열, 이동/노이즈 × 차량별 독립 난수 스트림 | `engine.py` · ADR 0005 |
| 출력 | `Sink` 인터페이스로 분리. 정답은 별도 파일 | `sink/` · ADR 0006 |

## 설계안 대비 바뀐 점
- GraphML 저장을 없애고 links.geojson 을 단일 원천으로 했다 (ADR 0006).
- OSM 신호 태그가 드물어 일반도로 교차로 신호 가정을 추가했다 (ADR 0003).
- 신호 정지선 접근 속도식에서 여유 거리를 빼면 정지선 직전에 멈춰 영영 도달하지 못하는 버그를
  테스트로 발견해, 여유 거리 없이 √(2·b·d) 를 쓰도록 고쳤다 (`test_vehicle_stops_and_waits_at_red_signal`).

## 알려진 한계 (이후 개선 후보)
- 차량끼리 상호작용이 없다(앞차 추종·대기열 없음). 정체는 규칙으로만 생긴다.
- 신호는 차량마다 독립 확률이라 같은 교차로의 차들이 같은 신호 주기를 공유하지 않는다.
- 경로 탐색이 정체를 고려하지 않는다(자유 흐름 기준).
- 좌회전·우회전 감속, 교차로 내부 궤적은 단순화했다(링크 끝점에서 바로 다음 링크로).
