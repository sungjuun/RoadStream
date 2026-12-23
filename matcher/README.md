# matcher — 맵매칭

원시 GPS 위치를 읽어, 차량이 어느 도로 링크의 어디를 달렸는지 정해 내보낸다.
점 하나씩 가까운 도로에 붙이지 않고 앞뒤 점을 이어서 가장 그럴듯한 경로를 고르며(HMM), 점을 잰 지 30초 뒤에 확정한다.

```
Kafka gps.raw.v1 ──▶ matcher (Kafka Streams) ──▶ Kafka gps.matched.v1   (키 vehicle_id, 타임스탬프 = 측정 시각)
                        ▲          └─ 차량별 상태: 메모리 + Kafka 백업 토픽
   PostGIS road_link ───┘ 시작할 때 한 번 읽음
```

설계 결정: [0013 알고리즘](../docs/decisions/0013-map-matching-algorithm.md) · [0014 확정 시점과 늦은 점](../docs/decisions/0014-when-to-decide.md) ·
[0015 Kafka Streams 와 exactly-once](../docs/decisions/0015-kafka-streams-exactly-once.md) ·
[0016 도로망](../docs/decisions/0016-road-network-in-postgis.md) · [0017 결과 형식](../docs/decisions/0017-matched-message-format.md)

기술: Java 17, Spring Boot 4.2 (spring-kafka, Actuator, Micrometer/Prometheus), Kafka Streams 4.4, JTS, Gradle Kotlin DSL.

## 실행

모든 명령은 저장소 루트에서. 먼저 준비할 것 두 가지:

- 루트 `.env` 에 `COLLECTOR_API_KEY` 와 `POSTGRES_PASSWORD` (`copy .env.example .env` 후 값을 바꾼다)
- 도로망 파일 `simulator/data/network/links.geojson` ([simulator/README.md](../simulator/README.md) 의 `build-network`)

```powershell
# 1) Kafka, PostGIS, 도로망 적재, 수집기, 맵매칭을 모두 띄운다
docker compose --env-file .env -f infra/docker-compose.yml up -d --build

# 2) 가상 차량 100대가 2분 동안 달린다 (맵매칭은 1배속 데이터로만 의미가 있다)
cd simulator; .\.venv\Scripts\python -m roadstream_sim run --sink http --mode realtime --start now --minutes 2 --out-dir data/output_live; cd ..

# 3) 매칭 결과를 본다. 첫 결과는 30초쯤 뒤에 나온다
docker exec roadstream-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic gps.matched.v1 --from-beginning --isolation-level read_committed --max-messages 5
```

| 주소 | 내용 |
|---|---|
| http://localhost:8082/actuator/health/readiness | 상태를 되살리고 처리를 시작하면 UP. Kafka 가 잠깐 멈춘 동안에도 UP 이다 |
| http://localhost:8082/actuator/prometheus | 지표 |
| http://localhost:8081 | Kafka UI 에서 `gps.matched.v1` 보기 |

도로망을 다시 만들었으면 적재한 뒤 맵매칭을 다시 시작한다. 도로망이 바뀌면 이전 상태는 저절로 버려진다.

```powershell
docker compose --env-file .env -f infra/docker-compose.yml up -d network-loader
docker compose --env-file .env -f infra/docker-compose.yml restart matcher
```

## 정확도 평가

시뮬레이터의 정답(`simulator/data/output/truth.jsonl`)과 대조해 방식별 정확도 표를 출력한다. 결과는 [docs/metrics.md](../docs/metrics.md) 에 누적한다.

```powershell
cd matcher
.\gradlew.bat evaluate                             # 다른 데이터로 재려면 -Pdata=<폴더>
```

매칭 결과를 `gps.matched.v1` 과 같은 형식의 파일(`<데이터 폴더>/matched.jsonl`)로 남길 수도 있다.
다음 단계인 5분 집계의 정확도를 Kafka 없이 잴 때 쓴다.

```powershell
.\gradlew.bat exportMatched                        # 다른 데이터는 -Pdata=<폴더>
```

## 테스트

```powershell
cd matcher
.\gradlew.bat test
```

Windows 쪽 Java 가 막힌 PC([collector/README.md](../collector/README.md) "검증 상태" 참고)에서는 컨테이너 안에서 돌린다. 저장소 루트에서:

```powershell
docker run --rm -v "${PWD}:/repo:ro" -v roadstream-gradle:/root/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal eclipse-temurin:17-jdk-noble sh -c "mkdir /tmp/r && cd /repo && cp -r matcher infra /tmp/r && ln -s /repo/simulator /tmp/r/simulator && cd /tmp/r/matcher && sh gradlew --no-daemon test"
```

마지막 `test` 를 `evaluate` 로 바꾸면 정확도 표가 나온다.

| 테스트 | 범위 | Docker |
|---|---|---|
| `VehicleMatcherTest` | 매칭 규칙: 반대 방향, 옆 도로, 신호 대기, 신호 끊김, 늦은 점, 중복 | 불필요 |
| `RoadNetworkTest` | 후보 링크 찾기, 도로를 따라간 거리 | 불필요 |
| `AccuracyTest`, `HmmAccuracyTest` | 표본 데이터의 정확도가 기준 아래로 떨어지면 실패 | 불필요 |
| `VehicleStateCodecTest` | 상태를 저장했다 되살려도 결과가 같은지, 상태 크기의 한도 | 불필요 |
| `MatchTopologyTest`, `MatchProcessorRestartTest` | 처리 흐름 전체: 평가 도구와 같은 결과, 조용한 차량, 시계가 빠른 단말, 읽을 수 없는 메시지, 재시작 | 불필요 |
| `StreamHealthIndicatorTest` | 매칭이 실제로 돌고 있을 때만 준비됐다고 답하는지 | 불필요 |
| `MatcherIntegrationTest` | 실제 Kafka·PostGIS 로 재시작 전후 결과가 같은지, 도로망 읽기, 지표 | 필요 |

## 처리량과 재시작 시험

시뮬레이터 데이터(`simulator/data/output/gps.jsonl`)의 차량 수를 늘려 Kafka 에 넣고 잰다. 결과는 [docs/metrics.md](../docs/metrics.md) 에 누적한다.
개발용과 컨테이너 이름이 같아 함께 띄울 수 없으니 개발용을 먼저 내린다. 볼륨은 따로라서 개발용 데이터는 그대로다.

```powershell
# 1) 맵매칭 이미지를 만든다
docker compose --env-file .env -f infra/docker-compose.yml build matcher
# 2) 처리량: 차량 1만 대의 점 290만 개를 쌓아 두고 얼마나 빨리 소화하는지 (약 3분)
python matcher/loadtest/loadtest.py throughput
# 3) 실시간: 1만 대가 1초에 한 점씩 보낼 때 밀리지 않는지, CPU 와 지연 (약 4분)
python matcher/loadtest/loadtest.py live
# 4) 재시작: 처리 도중 두 번 강제 종료하고, 빠지거나 두 번 나간 점이 없는지 입력과 대조 (약 2분)
python matcher/loadtest/loadtest.py restart
# 5) 시험 데이터까지 지운다
docker compose --env-file .env -f infra/docker-compose.yml -f matcher/loadtest/compose.yml down -v --remove-orphans
```

설정을 바꿔 비교하려면 `--set` 을 쓴다. 예: `restart --set SPRING_KAFKA_STREAMS_PROPERTIES_PROCESSING_GUARANTEE=at_least_once`
로 돌리면 두 번 나가는 점이 생긴다.
`matcher/loadtest/compose.yml` 의 CPU 번호는 논리 CPU 12개인 PC 기준이다.

## 지표

| 이름 | 뜻 |
|---|---|
| `roadstream_match_received_total` | 받은 점 |
| `roadstream_match_matched_total{late}` | 링크를 확정해 내보낸 점 |
| `roadstream_match_events_total{event}` | `DUPLICATE` 중복, `TOO_LATE` 3분보다 늦음, `NO_CANDIDATE` 50m 안에 링크 없음, `RESTART_*` 새 궤적 시작 |
| `roadstream_match_delay_ms` | 측정부터 확정까지 걸린 시간 (p50, p99) |
| `roadstream_match_distance_m` | GPS 점과 확정한 링크 사이 거리 (p50, p95). 정답이 없는 운영 환경에서 매칭 품질을 짐작하는 값 |
| `roadstream_match_vehicles` | 상태를 들고 있는 차량 수 |

## 설정 (`src/main/resources/application.yml`)

| 키 | 기본 | 설명 |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` (환경변수) | localhost:9094 | 컨테이너 안에서는 kafka:9092 |
| `NETWORK_DB_URL`, `POSTGRES_PASSWORD` (환경변수) | localhost:5433 | 도로망을 읽을 PostGIS |
| `MATCHER_THREADS` (환경변수) | 2 | 처리 스레드 수. 파티션 수(6)까지 의미가 있다 |
| `spring.kafka.streams.state-store-cache-max-size` | 128MB | 상태 캐시. 전체 차량 상태(1대에 약 5KB)보다 넉넉해야 한다. 모자라면 처리량이 1/3 로 준다 |
| `roadstream.matcher.lag` | 30s | 점을 재고 확정하기까지 기다리는 시간 |
| `roadstream.matcher.max-gap` / `late-limit` | 60s / 3m | 새 궤적으로 보는 간격 / 늦은 점을 받아 주는 한도 |
| `roadstream.matcher.silence` | 60s | 이만큼 조용한 차량은 남은 점을 마저 확정 |

점수식의 설정값은 바꾸면 정확도를 다시 재야 하므로 코드(`hmm/HmmParams.java`)에 있다.

## 검증 상태 (2026-12-23)

- [x] 테스트 58개 통과 (컨테이너 안에서 실행). 통합 테스트는 실제 Kafka 4.4.0 과 PostGIS 로 돌린다
- [x] `docker compose ... up -d --build` 한 번으로 도로망 적재부터 맵매칭까지 모두 뜸
- [x] 가상 차량 100대를 2분 흘려, Kafka 에 들어간 11,591점이 빠짐없이 한 번씩 매칭됨
- [x] 강제 종료, 인스턴스 추가·제거, Kafka 15초 중단: 모두 유실 0, 중복 0 ([docs/metrics.md](../docs/metrics.md))
- [x] 도로망을 바꿔 다시 띄우면 이전 상태를 버리고 새로 시작
- [ ] 실제 GPS 데이터로는 재 보지 못했다. 정확도는 모두 시뮬레이터 데이터 기준이다
