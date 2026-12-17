# RoadStream

가상 차량의 GPS를 실시간으로 수집해 도로 링크별 5분 대표속도를 산출하고,
소통 상황 지도와 교통정보 API로 제공하는 실시간 교통정보 스트림 파이프라인.

```
차량 시뮬레이터 → 수집기 → Kafka(원시 위치) → 맵매칭 → 속도 집계(5분)
→ 저장소(Redis 최신 / PostgreSQL+PostGIS 이력) → 제공 API → 소통 상황 지도
```

모든 데이터는 OpenStreetMap 등 공개 데이터와 직접 만든 가상 데이터만 사용한다.

## 구성

| 폴더 | 내용 | 상태 |
|---|---|---|
| `simulator/` | 마포구 도로망 준비 + 가상 차량 GPS 생성기 (Python) | 1주차 완료 |
| `collector/` | 수집기 | 예정 |
| `matcher/` | 맵매칭 | 예정 |
| `aggregator/` | 5분 속도 집계 | 예정 |
| `api/` | 제공 API | 예정 |
| `web/` | 소통 상황 지도 | 예정 |
| `infra/` | docker-compose, terraform, 모니터링 | 예정 |
| `docs/` | 설계 문서(`design/`), 의사결정 기록(`decisions/`), 측정 결과(`metrics.md`) | |

## 시작하기

시뮬레이터 실행 방법은 [simulator/README.md](simulator/README.md) 참고.
