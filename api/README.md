# api — 제공 API

도로 링크의 모양, 최신 5분 속도와 소통 등급(원활·서행·정체), 링크별 이력을 HTTP 로 제공한다.
데이터를 만들지 않고 읽기만 하므로 상태가 없고, 인스턴스를 늘리기만 하면 확장된다.

```
PostGIS road_link ──(시작할 때 한 번)──▶ api ──▶ GET /api/v1/links                       모든 링크의 모양과 이름
Redis             ──(1초마다)─────────▶     ──▶ GET /api/v1/speeds/latest               최신 5분 구간의 모든 링크
PostgreSQL link_speed_5m ──(요청마다)──▶     ──▶ GET /api/v1/links/{link_id}/speeds      링크 하나의 이력
```

- API 계약: [docs/api/traffic.md](../docs/api/traffic.md)
- 설계 결정: [0021 저장소](../docs/decisions/0021-speed-stores.md) · [0022 제공 API](../docs/decisions/0022-traffic-api.md) ·
  [0025 응답 캐시](../docs/decisions/0025-response-cache.md)

기술: Java 17, Spring Boot 4.2 (Spring MVC, Spring Data Redis, Spring JDBC, Actuator, Micrometer/Prometheus, springdoc), Gradle Kotlin DSL.

## 실행

[저장소 README](../README.md) 의 "한 번에 띄우기"로 전체를 띄운다.

| 주소 | 내용 |
|---|---|
| http://localhost:8084/swagger-ui.html | API 문서. 바로 불러 볼 수 있다 |
| http://localhost:8084/api/v1/speeds/latest | 최신 5분 속도 |
| http://localhost:8084/actuator/health | 상태 (Redis, PostgreSQL 포함) |
| http://localhost:8084/actuator/prometheus | 지표. `roadstream_api_window_end_seconds` 로 내주는 구간이 끝난 시각을, `http_server_requests_seconds` 로 요청 수와 응답 시간을 본다 |

도로망은 시작할 때 한 번 읽는다. 다시 적재했으면 api 도 다시 시작한다.

## 테스트

```powershell
cd api
.\gradlew.bat test
```

Windows 쪽 Java 가 막힌 PC([collector/README.md](../collector/README.md) "검증 상태" 참고)에서는 컨테이너 안에서 돌린다. 저장소 루트에서:

```powershell
docker run --rm -v "${PWD}:/repo:ro" -v roadstream-gradle:/root/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal eclipse-temurin:17-jdk-noble sh -c "mkdir /tmp/r && cd /repo && cp -r api infra /tmp/r && cd /tmp/r/api && sh gradlew --no-daemon test"
```

| 테스트 | 범위 | Docker |
|---|---|---|
| `CongestionLevelTest` | 소통 등급의 경계가 서울시 공개 기준과 같은지 | 불필요 |
| `LatestSpeedCacheTest` | 새 구간으로 넘어가는 때(링크가 모이는 중, 밀린 구간 여럿, 늦은 점), Redis 가 멈추거나 값을 잃었을 때 | 불필요 |
| `ApiIntegrationTest` | 실제 Redis·PostGIS 로 응답 형식, 압축과 304, 최신 구간 고르기, 이력 기간, 오류 응답, 저장소가 멈췄다 돌아올 때 | 필요 |

## 부하 측정

k6 로 초당 요청 수를 단계별로 올려 API 한 대의 한계를 잰다. 결과는 [docs/metrics.md](../docs/metrics.md) 에 누적한다.
수집부터 집계까지 띄우지 않아도 되게, 집계가 저장하는 모양 그대로의 값을 Redis 에 넣고 잰다.
개발용과 컨테이너 이름이 같아 함께 띄울 수 없으니 개발용을 먼저 내린다. 볼륨은 따로라서 개발용 데이터는 그대로다.

```powershell
# 1) 측정용으로 띄운다 (API 를 CPU 2개에 고정)
docker compose --env-file .env -f infra/docker-compose.yml -f api/loadtest/compose.yml up -d --build --wait api
# 2) 잰다 (약 1분 40초, 끝나면 표가 나온다)
docker compose --env-file .env -f infra/docker-compose.yml -f api/loadtest/compose.yml run --rm k6
# 3) 측정 데이터까지 지운다
docker compose --env-file .env -f infra/docker-compose.yml -f api/loadtest/compose.yml down -v
```

조건은 `run --rm -e RATES=1000,2000 k6` 처럼 바꾼다.

| 변수 | 기본 | 설명 |
|---|---|---|
| `RATES` | 1000,2000,5000,10000,15000,20000,25000,30000 | 단계별 초당 요청 수 |
| `URL` | 최신 속도 | 부를 주소. 컨테이너 안이라 `http://api:8084/...` 로 쓴다 |
| `CHECK` | 0 | 1 이면 전에 받은 것과 같은지만 묻는다 (`If-None-Match`) |
| `STEP_S` / `WARMUP_S` | 7 / 15 | 단계 길이와 준비 운전(초). 막 띄운 API 는 준비 운전을 빼면 느리게 나온다 |
| `VUS` | 400 | 동시에 응답을 기다릴 수 있는 요청 수 |

`api/loadtest/compose.yml` 의 CPU 번호는 논리 CPU 12개인 PC 기준이다.

## 설정 (`src/main/resources/application.yml`)

| 환경변수 | 기본 | 설명 |
|---|---|---|
| `REDIS_HOST`, `REDIS_PORT` | localhost, 6380 | 최신 값을 읽을 Redis |
| `SPEED_DB_URL`, `POSTGRES_PASSWORD` | localhost:5433 | 도로망과 이력을 읽을 PostgreSQL |

## 검증 상태 (2026-12-23)

- [x] 테스트 37개 통과 (컨테이너 안에서 실행). 통합 테스트는 실제 Redis 8 과 PostGIS 로 돌린다
- [x] 가상 차량 1,000대가 달리는 동안, 5분 구간이 끝나고 70초쯤 뒤에 새 구간을 내준다 ([docs/metrics.md](../docs/metrics.md))
- [x] 링크 774개의 모양 응답 285KB 가 압축으로 47KB. 모양도 속도도 받은 적이 있으면 본문 없이 304
- [x] 부하 측정: 최신 속도 응답은 API 1대(CPU 2개)로 초당 15,000건까지 p99 20ms 이하, 최대 약 28,600건. 응답 캐시를 넣기 전에는 최대 735건이었다
- [x] Redis 가 멈춰도 최신 속도는 마지막 값을 계속 준다. PostgreSQL 이 멈추면 이력만 503 과 `Retry-After`, 되살아나면 저절로 정상
- [ ] 인증과 호출 제한은 아직 없다. 그래서 이 PC 에서만 열어 둔다
