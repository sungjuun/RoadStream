# aggregator — 링크별 5분 대표속도

매칭된 점을 도로 링크별로 모아 5분 대표속도를 내고, 최신 값은 Redis 에, 이력은 PostgreSQL 에 저장한다.
이력은 달마다 나눈 표에 13개월 보관하고, 다음 달 표를 만들고 지난 달을 지우는 일도 집계가 한다.
구간이 끝나고 60초 뒤에 공개하며, 그 뒤에 온 점은 더해서 고친 값을 다시 공개한다.
도로 위의 차 가운데 일부만 GPS 를 보낼 때는(`PROBE_SHARE`), 점이 적은 구간이 신호에 서 있던 시간을 앞 30분에서 빌려 값을 낸다.

```
Kafka gps.matched.v1 ──▶ aggregator (Kafka Streams) ──▶ Kafka link.speed.5m.v1 ─┬▶ Redis       최신 1시간
   키 vehicle_id            │ 키를 link_id 로 바꿔 다시 나누기      키 link_id        └▶ PostgreSQL  이력 (link_speed_5m)
                            └ 링크×구간별 합계: 메모리 + Kafka 백업 토픽
```

설계 결정: [0018 대표속도](../docs/decisions/0018-representative-speed.md) · [0019 공개 시점](../docs/decisions/0019-when-to-publish.md) ·
[0020 다시 나누기와 전달 보장](../docs/decisions/0020-rekey-and-delivery.md) · [0021 저장소](../docs/decisions/0021-speed-stores.md) ·
[0026 표본이 적은 링크](../docs/decisions/0026-borrow-stopped-time.md) · [0027 GPS 를 보내는 차의 비율](../docs/decisions/0027-probe-share.md) ·
[0028 뒤 구간 다시 내기](../docs/decisions/0028-republish-later-windows.md) · [0034 이력 보존](../docs/decisions/0034-monthly-history.md)

기술: Java 17, Spring Boot 4.2 (spring-kafka, Spring Data Redis, Spring JDBC, Actuator, Micrometer/Prometheus), Kafka Streams 4.4,
Gradle Kotlin DSL.

## 실행

[저장소 README](../README.md) 의 "한 번에 띄우기"로 전체를 띄운 뒤, 저장소 루트에서 값을 본다.

```powershell
# 대표속도 토픽
docker exec roadstream-kafka /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic link.speed.5m.v1 --from-beginning --isolation-level read_committed --max-messages 5
# 이력: 구간마다 값이 나온 링크 수 (시각은 UTC 로 나온다)
docker exec roadstream-postgres psql -U roadstream -c "SELECT window_start, count(*) AS links, sum(point_count) AS points FROM link_speed_5m GROUP BY 1 ORDER BY 1 DESC LIMIT 12"
# 이력: 달마다의 표와 크기
docker exec roadstream-postgres psql -U roadstream -c "SELECT inhrelid::regclass AS month, pg_size_pretty(pg_total_relation_size(inhrelid)) AS size FROM pg_inherits WHERE inhparent = 'link_speed_5m'::regclass ORDER BY 1"
# 최신: Redis 에 있는 구간
docker exec roadstream-redis redis-cli --scan --pattern "speed:5m:*"
```

| 주소 | 내용 |
|---|---|
| http://localhost:8083/actuator/health/readiness | 상태를 되살리고 집계를 시작하면 UP. 저장소가 멈춰도 UP 이다 |
| http://localhost:8083/actuator/prometheus | 지표 |

## 정확도 평가

매칭 결과 파일로 대표속도를 내고 시뮬레이터의 정답과 대조한다. 결과는 [docs/metrics.md](../docs/metrics.md) 에 누적한다.

```powershell
cd matcher; .\gradlew.bat exportMatched; cd ..     # 매칭 결과를 simulator/data/output/matched.jsonl 로 남긴다
cd aggregator; .\gradlew.bat evaluate              # 다른 데이터는 -Pdata=<폴더>, 일부 차량만 쓰려면 -Pvehicles=100
```

Windows 쪽 Java 가 막힌 PC 에서는 저장소 루트에서 둘을 한 번에 돌린다(약 1분). 매칭 결과를 남길 수 있게 데이터 폴더만 쓰기를 허용한다.

```powershell
docker run --rm -v "${PWD}:/repo:ro" -v "${PWD}/simulator/data:/repo/simulator/data" -v roadstream-gradle:/root/.gradle eclipse-temurin:17-jdk-noble sh -c "mkdir /tmp/r && cd /repo && cp -r matcher aggregator /tmp/r && ln -s /repo/simulator /tmp/r/simulator && cd /tmp/r/matcher && sh gradlew --no-daemon -q exportMatched && cd ../aggregator && sh gradlew --no-daemon -q evaluate"
```

### 도로 위의 차 일부만 GPS 를 보낼 때

`-Pvehicles=100` 은 그 100대만 GPS 를 보낸 것으로 보고 값을 낸다. 참값은 그대로 모든 차로 낸다. 점이 적은 구간은 신호에 서 있던
시간을 앞 30분에서 빌려 공개하므로([0026](../docs/decisions/0026-borrow-stopped-time.md)), 표마다 잰 값과 "빌린 뒤"의 값이 나란히 나온다.
어느 100대냐에 따라 결과가 조금씩 다르므로, `-Pgroups=10` 을 더해 100대씩 10조를 따로 재서 합친다. 자료는 두 벌이다.

| 자료 | 내용 |
|---|---|
| `eval_normal` | 기본 설정, 07:00~08:00. 마포대로가 10분에 걸쳐 막힌다 |
| `eval_sudden` | [`config/sudden.yaml`](../simulator/config/sudden.yaml), 10:00~11:00. 간선도로 13곳이 2분 만에 막힌다. 값이 정체를 늦게 따라가지 않는지 본다 |

```powershell
# 1) 자료를 만든다 (벌마다 약 1분 30초, 매칭 결과까지 1.9GB. simulator/data/ 는 커밋하지 않는다)
cd simulator
.\.venv\Scripts\python -m roadstream_sim run --vehicles 1000 --out-dir data/eval_normal
.\.venv\Scripts\python -m roadstream_sim --config config/sudden.yaml run --out-dir data/eval_sudden
cd ..
# 2) 맵매칭을 거쳐 잰다 (벌마다 약 2분)
$data = "-Pdata=../simulator/data/eval_normal"
docker run --rm -v "${PWD}:/repo:ro" -v "${PWD}/simulator/data:/repo/simulator/data" -v roadstream-gradle:/root/.gradle eclipse-temurin:17-jdk-noble sh -c "mkdir /tmp/r && cd /repo && cp -r matcher aggregator /tmp/r && ln -s /repo/simulator /tmp/r/simulator && cd /tmp/r/matcher && sh gradlew --no-daemon -q exportMatched $data && cd ../aggregator && sh gradlew --no-daemon -q evaluate $data -Pvehicles=100 -Pgroups=10"
```

## 테스트

```powershell
cd aggregator
.\gradlew.bat test
```

Windows 쪽 Java 가 막힌 PC([collector/README.md](../collector/README.md) "검증 상태" 참고)에서는 컨테이너 안에서 돌린다. 저장소 루트에서:

```powershell
docker run --rm -v "${PWD}:/repo:ro" -v roadstream-gradle:/root/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal eclipse-temurin:17-jdk-noble sh -c "mkdir /tmp/r && cd /repo && cp -r aggregator infra /tmp/r && ln -s /repo/simulator /tmp/r/simulator && cd /tmp/r/aggregator && sh gradlew --no-daemon test"
```

| 테스트 | 범위 | Docker |
|---|---|---|
| `SpeedTotalTest`, `LinkWindowTest` | 합계 규칙: 평균, 차량 수, 점이 섞이는 순서와 무관한 값, 저장했다 되살리기, 구간 경계 | 불필요 |
| `SpeedEstimatorTest` | 점이 적은 구간의 값: 신호에 서 있던 시간만 앞 30분에서 빌리는지, 손으로 계산한 값과 견준다 | 불필요 |
| `SpeedAccuracyTest` | 표본 데이터의 정확도가 기준 아래로 떨어지면 실패 | 불필요 |
| `SpeedTopologyTest` | 처리 흐름 전체: 공개 시점, 늦은 점, 앞 구간이 바뀌면 뒤 구간도 다시 내기, 시계가 빠른 단말, 차가 끊긴 밤, 밀린 점 따라잡기, 읽을 수 없는 메시지 | 불필요 |
| `StreamHealthIndicatorTest` | 집계가 실제로 돌고 있을 때만 준비됐다고 답하는지 | 불필요 |
| `TruthTest`, `SpeedFormulaTest`, `JamOnsetTest` | 정확도 평가 도구 자체 | 불필요 |
| `HistoryMonthsTest` | 실제 PostGIS 로 달과 해가 바뀔 때, 표가 없거나 이미 지운 달의 값, 지난 달 지우기, 시계가 틀렸을 때, 나누기 전의 표 옮기기 | 필요 |
| `AggregatorIntegrationTest` | 실제 Kafka·Redis·PostGIS 로 재시작 전후 값이 같은지, PostgreSQL 이 멈췄다 돌아와도 빠짐없는지 | 필요 |

## 처리량과 재시작 시험

시뮬레이터 데이터(`simulator/data/output/gps.jsonl`)의 차량 수를 늘려 실제 맵매칭에 통과시킨 결과를 쓴다.
개발용과 컨테이너 이름이 같아 함께 띄울 수 없으니 개발용을 먼저 내린다. 볼륨은 따로라서 개발용 데이터는 그대로다.

```powershell
# 1) 이미지를 만든다
docker compose --env-file .env -f infra/docker-compose.yml build matcher aggregator api
# 2) 처리량: 차량 1만 대의 점 290만 개를 쌓아 두고 얼마나 빨리 소화하는지 (약 3분. 다시 돌리면 쌓아 둔 점을 써서 1분)
python aggregator/loadtest/loadtest.py throughput
# 3) 실시간: 1만 대가 1초에 한 점씩 보낼 때 밀리지 않는지, 구간이 끝나고 언제 API 에 보이는지 (약 5~10분)
python aggregator/loadtest/loadtest.py live
# 4) 재시작: 집계를 두 번 강제 종료하고 PostgreSQL 을 1분 멈춘 결과가, 아무 일 없이 돌린 결과와 같은지 (약 5분)
#    앞 구간에서 빌려 낸 값은 구간끼리 얽혀 더 까다로우므로 비율을 낮춰 확인한다
python aggregator/loadtest/loadtest.py restart --set PROBE_SHARE=0.1
# 5) 시험 데이터까지 지운다
docker compose --env-file .env -f infra/docker-compose.yml -f aggregator/loadtest/compose.yml down -v --remove-orphans
```

`restart --set SPRING_KAFKA_STREAMS_PROPERTIES_PROCESSING_GUARANTEE=at_least_once` 로 돌리면 두 번 더해진 값이 생긴다(재 보니 2,098개 중 464개).
`aggregator/loadtest/compose.yml` 의 CPU 번호는 논리 CPU 12개인 PC 기준이다.

## 지표

| 이름 | 뜻 |
|---|---|
| `roadstream_aggregate_points_total` | 합계에 더한 점 |
| `roadstream_aggregate_too_late_total` | 고칠 수 있는 기한(1시간)을 넘겨 버린 점 |
| `roadstream_aggregate_published_total{correction}` | 공개한 값. `correction="true"` 는 이 구간이나 앞 구간에 늦은 점이 더해져 고친 값 |
| `roadstream_aggregate_publish_delay_ms` | 구간이 끝나고 처음 공개할 때까지 걸린 시간 (p50, p99) |
| `roadstream_aggregate_windows` | 합계를 들고 있는 링크×구간 수 |
| `roadstream_history_ready_until_seconds` | 이때까지의 값을 저장할 표가 있다 |
| `roadstream_history_expired_months` | 보존 기간이 지났는데 지우지 못한 달의 수 |
| `roadstream_history_skipped_total` | 보존 기간을 벗어나 저장하지 않은 값 |
| `spring_kafka_listener_seconds_count{name=~"(redis\|postgres)-writer-0",result="failure"}` | 저장소에 쓰지 못한 횟수. 저장소가 멈춰 있는 동안 10초쯤마다 늘어난다 |

저장소에 아직 쓰지 못한 값의 수는 소비자 그룹 `roadstream-speed-redis`, `roadstream-speed-postgres` 의 LAG 으로 본다(Kafka UI 의 Consumers).
다 읽었을 때도 6 으로 보인다. 집계가 트랜잭션으로 쓰므로, 끝났다는 표시가 파티션마다 한 칸을 차지하기 때문이다.
소비자가 스스로 내는 지표 `kafka_consumer_fetch_manager_records_lag_max` 는 이 용도로 쓸 수 없다. 메시지를 가져올 때만 계산하는 지표라,
저장에 실패해 같은 묶음을 다시 쓰는 동안에는 값이 비어 있다(NaN).

## 설정 (`src/main/resources/application.yml`)

| 키 | 기본 | 설명 |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` (환경변수) | localhost:9094 | 컨테이너 안에서는 kafka:9092 |
| `REDIS_HOST`, `REDIS_PORT` (환경변수) | localhost, 6380 | 최신 값을 넣을 Redis |
| `SPEED_DB_URL`, `POSTGRES_PASSWORD` (환경변수) | localhost:5433 | 이력을 넣을 PostgreSQL |
| `AGGREGATOR_THREADS` (환경변수) | 2 | 처리 스레드 수 |
| `PROBE_SHARE` (환경변수) | 1.0 | 도로 위의 차 가운데 GPS 를 보내는 차의 비율 (0 초과 1 이하). 1이면 잰 값 그대로 공개한다. 1보다 작으면 점이 적은 구간의 값을 앞 30분에서 빌려 낸다. 전체를 띄울 때는 저장소 루트의 `.env` 에 `PROBE_SHARE=0.1` 처럼 적는다 |
| `roadstream.aggregator.publish-delay` | 60s | 구간이 끝나고 공개하기까지 기다리는 시간 |
| `roadstream.aggregator.correction-limit` | 1h | 늦은 점으로 값을 고쳐 주는 한도. 합계는 뒤 구간이 빌려 갈 수 있게 30분 더 들고 있는다 |
| `roadstream.aggregator.history-months` | 13 | 이력을 이번 달까지 쳐서 몇 달 보관할지. **줄이면 다음에 띄울 때 그만큼 바로 지워지고 되돌릴 수 없다** |

## 검증 상태 (2026-12-29)

- [x] 테스트 75개 통과 (컨테이너 안에서 실행). 통합 테스트는 실제 Kafka 4.4.0, Redis 8, PostGIS 로 돌린다
- [x] 가상 차량 1,000대가 42분 달리는 동안 집계를 두 번 강제 종료하고 PostgreSQL 을 1분 멈췄지만, 두 저장소의 값 5,628개가 한 번에 계산한
  값과 모두 같음 ([docs/metrics.md](../docs/metrics.md))
- [x] `PROBE_SHARE=0.1` 로 57분 달리는 동안 집계를 두 번 강제 종료해도, 앞 구간에서 빌려 낸 값까지 8,934개가 한 번에 계산한 값과 모두 같음.
  1이면 이 기능을 넣기 전과 똑같은 값을 냄
- [x] 5분 구간이 끝나고 70초 뒤 API 에서 보임. 집계가 공개 직전에 죽으면 76초
- [x] 차량 1만 대가 1초에 한 점씩 보내도 밀리지 않고 CPU 2개의 8% 만 쓴다. 쌓인 점은 초당 20만 건 소화한다
- [x] 12월 31일 밤부터 1월 1일 새벽까지의 값 37,152개를 넣어 두 달의 표에 빠짐없이 들어감. 691만 행짜리 지난 달을 스스로 지움
- [ ] 실제 시각으로 달이 바뀌는 것은 아직 지켜보지 못했다
- [ ] 집계를 여러 대로 늘려 돌려 보지 않았다. 지금은 1대로 충분하다
- [ ] 정확도는 모두 시뮬레이터 데이터 기준이다. 실제 GPS 로는 재 보지 못했다
