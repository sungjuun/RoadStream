# collector — GPS 수집기

단말(시뮬레이터)이 HTTP 로 보낸 GPS 배치를 검증해 Kafka `gps.raw.v1` 에 넣는다.
불량 레코드는 사유와 함께 `gps.invalid.v1` 에 남긴다. 상태를 갖지 않아 인스턴스를 늘리기만 하면 확장된다.

```
simulator ──HTTP POST /api/v1/gps──▶ collector ──▶ Kafka gps.raw.v1      (키 vehicle_id, 타임스탬프 = 측정 시각)
           ◀── 202 / 503+Retry-After ──        └─▶ Kafka gps.invalid.v1  (불량 원본 + 사유)
```

- API 계약: [docs/api/collector.md](../docs/api/collector.md)
- 설계 결정: [0007 스택](../docs/decisions/0007-collector-stack.md) · [0008 API](../docs/decisions/0008-collector-api-contract.md) ·
  [0009 메시지](../docs/decisions/0009-kafka-message-format.md) · [0010 at-least-once](../docs/decisions/0010-at-least-once-delivery.md) ·
  [0011 DLQ](../docs/decisions/0011-invalid-record-dlq.md) · [0012 부하 측정](../docs/decisions/0012-load-test-method.md)

기술: Java 17, Spring Boot 4.2 (Spring MVC, spring-kafka, Actuator, Micrometer/Prometheus, springdoc), Gradle Kotlin DSL.

## 준비

- JDK 17 (Gradle toolchain 이 맞는 JDK 를 찾는다), Docker Desktop (Kafka, 통합 테스트)
- 저장소 루트에 `.env` 를 만든다 (커밋하지 않는다):

```powershell
copy .env.example .env
# .env 의 COLLECTOR_API_KEY 와 POSTGRES_PASSWORD 를 각각 임의의 긴 값으로 바꾼다 (하나라도 없으면 compose 가 시작하지 않는다). 예) 생성:
python -c "import secrets; print(secrets.token_urlsafe(32))"
```

## 실행

모든 명령은 저장소 루트에서.

```powershell
# A) 전부 컨테이너로: Kafka + Kafka UI + 수집기 (맵매칭과 PostGIS 도 함께 뜬다. 수집기까지만이면 끝에 collector kafka-ui 를 붙인다)
docker compose --env-file .env -f infra/docker-compose.yml up -d --build

# B) Kafka 만 컨테이너, 수집기는 로컬에서 (개발할 때). bootRun 은 루트 .env 를 읽는다
docker compose --env-file .env -f infra/docker-compose.yml up -d kafka kafka-ui
cd collector; .\gradlew.bat bootRun
```

| 주소 | 내용 |
|---|---|
| http://localhost:8080/swagger-ui.html | API 문서 |
| http://localhost:8080/actuator/health | 상태 (Kafka 포함) |
| http://localhost:8080/actuator/prometheus | 지표 |
| http://localhost:8081 | Kafka UI (토픽·메시지 보기) |

데이터 보내기 (simulator 폴더에서):

```powershell
.\.venv\Scripts\python -m roadstream_sim replay --speed 10
```

10배속은 수집기만 볼 때 쓴다. 시각이 압축되므로 맵매칭까지 볼 때는 1배속으로 보낸다 ([matcher/README.md](../matcher/README.md)).

정리: `docker compose --env-file .env -f infra/docker-compose.yml down` (Kafka 데이터까지 지우려면 `-v`)

## 테스트

```powershell
cd collector
.\gradlew.bat test
```

Windows 쪽 Java 가 막힌 PC(아래 "검증 상태" 참고)에서는 컨테이너 안에서 돌린다. 저장소 루트에서:

```powershell
docker run --rm -v "${PWD}/collector:/src:ro" -v roadstream-gradle:/home/gradle/.gradle -v /var/run/docker.sock:/var/run/docker.sock -e TESTCONTAINERS_HOST_OVERRIDE=host.docker.internal gradle:8.11.1-jdk17 bash -c "cp -r /src /tmp/c && cd /tmp/c && chmod +x gradlew && ./gradlew --no-daemon test"
```

| 테스트 | 범위 | Docker |
|---|---|---|
| `GpsValidatorTest` | 검증 규칙 전부 (사유별, 경계값) | 불필요 |
| `GpsControllerTest` | 부분 수락, 400/401/413/503, 인코딩한 주소로 인증 우회 불가, 지표 (Kafka 는 목 객체) | 불필요 |
| `GpsPublisherTest` | DLQ 전송 실패 처리 (Kafka 는 목 객체) | 불필요 |
| `KafkaUnavailableTest` | 실제 서버를 Kafka 없이 띄워 readiness·수집 API 503, 인증 확인 | 불필요 |
| `CollectorIntegrationTest` | 실제 Kafka(Testcontainers)에 키·타임스탬프·값·DLQ 확인, 인증, readiness | 필요 |

## 부하 측정

k6 로 초당 요청 수를 단계별로 올려 수집기 한 대의 한계를 잰다. 결과는 [docs/metrics.md](../docs/metrics.md) 에 누적한다.
개발용과 컨테이너 이름이 같아 함께 띄울 수 없으니 개발용을 먼저 내린다. 볼륨은 따로라서 개발용 데이터는 그대로다.

```powershell
# 1) 측정용으로 띄운다 (수집기를 CPU 2개에 고정)
docker compose --env-file .env -f infra/docker-compose.yml -f collector/loadtest/compose.yml up -d --build --wait collector
# 2) 잰다 (약 1분 30초, 끝나면 표가 나온다)
docker compose --env-file .env -f infra/docker-compose.yml -f collector/loadtest/compose.yml run --rm k6
# 3) 측정 데이터까지 지운다
docker compose --env-file .env -f infra/docker-compose.yml -f collector/loadtest/compose.yml down -v
```

조건은 `run --rm -e BATCH=500 -e RATES=100,200 k6` 처럼 바꾼다.

| 변수 | 기본 | 설명 |
|---|---|---|
| `BATCH` | 100 | 요청당 레코드 수 |
| `RATES` | 50,500,1000,1500,2000,2500,3000 | 단계별 초당 요청 수 |
| `STEP_S` / `WARMUP_S` | 7 / 15 | 단계 길이와 준비 운전(초). 막 띄운 수집기는 준비 운전을 빼면 느리게 나온다 |
| `VUS` | 300 | 동시에 응답을 기다릴 수 있는 요청 수 |

`collector/loadtest/compose.yml` 의 CPU 번호는 논리 CPU 12개인 PC 기준이다.

## 설정 (`src/main/resources/application.yml`)

| 키 | 기본 | 설명 |
|---|---|---|
| `KAFKA_BOOTSTRAP_SERVERS` (환경변수) | localhost:9094 | 컨테이너 안에서는 kafka:9092 |
| `COLLECTOR_API_KEY` (환경변수) | 빈 값 | 비면 인증 꺼짐(경고 로그). 로컬 개발 전용 |
| `roadstream.collector.max-batch-size` | 1000 | 초과 시 413 |
| `roadstream.collector.service-area.*` | 서울 범위 | 밖이면 OUT_OF_AREA |
| `roadstream.collector.max-future-skew` / `max-age` | 60s / 1h | FUTURE_TIMESTAMP / TOO_OLD 기준 |
| `roadstream.collector.publish-timeout` | 10s | 저장 확인 대기 한도 → 503 |
| `roadstream.collector.topics.*` | gps.raw.v1, gps.invalid.v1, 6 파티션, 3일 | 시작 시 없으면 생성 |

## 코드 구성

```
src/main/java/io/roadstream/collector/
├─ api/          GpsController, ApiKeyFilter(상수 시간 비교), ApiExceptionHandler(400/413/503), 응답 DTO
├─ validation/   GpsValidator(레코드 단위 검증·정규화), RejectReason, ValidationResult
├─ model/        GpsEvent(Kafka 값), InvalidGpsEvent(DLQ 값)
├─ publish/      GpsPublisher(배치 전송 후 일괄 확인), KafkaHealthIndicator
├─ metrics/      IngestMetrics
└─ config/       CollectorProperties, KafkaTopicsConfig, Clock 빈
```

## 검증 상태 (2026-12-23)

이 PC 의 Windows 쪽 Java 는 NIO 루프백 연결이 막혀 있어(보안 프로그램 nProtect 로 추정) `gradlew` 를 직접 실행할 수 없다.
Docker 는 정상이라 빌드와 테스트는 컨테이너 안에서 했다.

- [x] 컴파일, 테스트 47개 통과. 통합 테스트는 Kafka 이미지를 compose 와 같은 `apache/kafka:4.4.0` 으로 바꿔 돌렸다.
      기본값인 `apache/kafka-native:4.4.0` 으로는 아직 돌려 보지 않았다
- [x] `docker compose ... up -d --build` 로 Kafka 와 수집기가 healthy. Kafka UI 에서 토픽과 메시지가 보임
- [x] replay 로 보낸 5,000건이 모두 gps.raw.v1 에 저장됨. 키·타임스탬프는 통합 테스트로 확인
- [x] Kafka 를 멈추면 readiness 와 수집 API 가 503. 멈춘 동안 replay 한 1,000건은 다시 켠 뒤 재전송되어 1,000건 그대로 저장
- [x] Kafka 컨테이너를 다시 만들어도 토픽과 데이터 유지
- [x] 부하 측정: 수집기 1대(CPU 2개)로 15만 건/초까지 안정, 최대 약 29만 건/초, 유실 0 ([docs/metrics.md](../docs/metrics.md))

알려진 문제: 실행 중에 Kafka 가 멈추면 수집기는 10초(`delivery.timeout.ms`) 뒤에 503 을 준다. 시뮬레이터의 기본 대기 시간도
10초(`http_timeout_s`)라서 503 을 받기 전에 시간 초과로 재시도한다. 재시도는 되지만 `Retry-After` 가 쓰이지 않는다.
