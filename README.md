# RoadStream

[![자동 검사](https://github.com/sungjuun/RoadStream/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/sungjuun/RoadStream/actions/workflows/ci.yml)

가상 차량의 GPS를 실시간으로 수집해 도로 링크별 5분 대표속도를 산출하고,
소통 상황 지도와 교통정보 API로 제공하는 실시간 교통정보 스트림 파이프라인.

![마포구 소통 상황 지도. 막힌 도로일수록 붉고 굵다](docs/images/traffic-map.jpg)

```
차량 시뮬레이터 → 수집기 → Kafka(원시 위치) → 맵매칭 → 속도 집계(5분)
→ 저장소(Redis 최신 / PostgreSQL+PostGIS 이력) → 제공 API → 소통 상황 지도
```

모든 데이터는 OpenStreetMap 등 공개 데이터와 직접 만든 가상 데이터만 사용한다. 지도에 보이는 것은 실제 교통 상황이 아니다.

## 지금까지의 결과

이 PC 한 대(i5-12500, Docker 메모리 8GB)에서 서비스마다 1대, CPU 2개로 잰 값이다. 조건과 개선 전후는 [docs/metrics.md](docs/metrics.md) 에 있다.

| 단계 | 결과 |
|---|---|
| 수집 | 15만 건/초까지 p99 60ms 이하. 유실 0, 중복 0 |
| 맵매칭 | 정확도 93.9% (달리는 중 96.6%), 5.5만 건/초 |
| 5분 대표속도 | 실제 속도와의 평균 오차 2.2km/h, 소통 등급(지도의 색) 일치 92%, 20만 건/초 |
| 차 열에 하나만 GPS 를 보낼 때 | 평균 오차 8.65 → 5.85km/h, 소통 등급 일치 71 → 77%. 점이 적은 링크는 신호에 서 있던 시간을 앞 30분에서 빌려 값을 낸다 (`PROBE_SHARE=0.1`. 시뮬레이터는 모든 차가 보내므로 기본값은 1) |
| 제공 API | 최신 속도 응답 초당 15,000건까지 p99 20ms 이하. 응답 캐시를 넣기 전에는 초당 735건에서 막혔다 |
| 지연 | 5분 구간이 끝나고 70초쯤 뒤 API 에서 보인다. 지도는 30초마다 새로 읽는다 |
| 장애 | 집계를 강제 종료하고 PostgreSQL 을 멈춰도 빠지거나 두 번 더해진 값이 없다. Redis 가 멈춰도 지도는 마지막 값으로 계속 나온다 |
| 감시 | 집계가 죽으면 80초 뒤에 경보가 울리고, 되살리면 저절로 풀린다. 정상으로 1시간 돌리는 동안 잘못 울린 경보는 0건이다 |

GitHub 에 올릴 때마다 [자동 검사](infra/README.md#자동-검사)가 빈 리눅스 컴퓨터에서 테스트 324개를 돌리고, 이미지 다섯 개를 처음부터 만들어
표본 GPS 가 지도 주소까지 흐르는지 본다. 5분쯤 걸리고, 일부러 망가뜨린 여덟 곳을 모두 잡아냈다.

## 구성

| 폴더 | 내용 | 상태 |
|---|---|---|
| `simulator/` | 마포구 도로망 준비 + 가상 차량 GPS 생성기 (Python) | 1주차 완료 |
| `collector/` | 수집기: HTTP 배치 수신 → 검증 → Kafka (Java 17, Spring Boot 4.2) | 2주차 완료 |
| `matcher/` | 맵매칭: GPS 점 → 달린 링크와 위치 (Java 17, Kafka Streams) | 3주차 완료 |
| `aggregator/` | 5분 속도 집계 → Redis, PostgreSQL (Java 17, Kafka Streams) | 4주차 완료, 6주차 표본이 적은 링크, 8주차 이력 보존 |
| `api/` | 제공 API: 도로 모양, 최신 속도와 소통 등급, 이력 (Java 17, Spring Boot 4.2) | 4주차 완료, 5주차 응답 캐시, 8주차 접근 제한 |
| `web/` | 소통 상황 지도 (React, MapLibre) | 4주차 완료 |
| `infra/` | docker-compose (Kafka KRaft, Kafka UI, PostGIS, Redis, 위의 서비스 모두), 감시와 경보 (Prometheus, Grafana) | 5주차 완료, terraform 예정 |
| `.github/` | 자동 검사 (GitHub Actions) | 7주차 완료 |
| `docs/` | API 계약(`api/`), 설계 문서(`design/`), 의사결정 기록(`decisions/`), 측정 결과(`metrics.md`) | |

폴더마다 README 에 실행, 테스트, 시험 방법이 있다.

## 한 번에 띄우기

Docker Desktop(메모리 8GB 이상 할당)과 Python 3.11 이상이 필요하다. 명령은 저장소 루트에서 PowerShell 로 실행한다.

처음 한 번만:

```powershell
# 비밀값: .env 를 만들고 세 값을 각각 임의의 긴 값으로 바꾼다. 커밋하지 않는다
copy .env.example .env
# 도로망: OpenStreetMap 에서 받는다 (1~2분)
cd simulator
python -m venv .venv
.\.venv\Scripts\python -m pip install -e ".[dev]"
.\.venv\Scripts\python -m roadstream_sim build-network
cd ..
```

그다음부터:

```powershell
# 1) 수집기부터 지도까지 모두 띄운다 (이미지를 처음 만들 때는 몇 분 걸린다)
docker compose --env-file .env -f infra/docker-compose.yml up -d --build
# 2) 가상 차량 1,000대가 15분 동안 달린다
cd simulator; .\.venv\Scripts\python -m roadstream_sim run --vehicles 1000 --sink http --mode realtime --start now --minutes 15 --out-dir data/output_live; cd ..
```

http://localhost:8085 를 연다. 5분 구간(0분, 5분, 10분 …)이 끝나고 1~2분 지나면 도로에 색이 나타난다.

| 주소 | 내용 |
|---|---|
| http://localhost:8085 | 소통 상황 지도 |
| http://localhost:3001 | 감시 화면 (Grafana) |
| http://localhost:8084/swagger-ui.html | 제공 API 문서 |
| http://localhost:8080/swagger-ui.html | 수집 API 문서 |
| http://localhost:8081 | Kafka UI (토픽·메시지 보기) |

정리: `docker compose --env-file .env -f infra/docker-compose.yml down` (쌓인 데이터까지 지우려면 `-v`)
