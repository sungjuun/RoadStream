# 수집 API (collector) v1

설계 근거: [ADR 0008](../decisions/0008-collector-api-contract.md), [0009](../decisions/0009-kafka-message-format.md), [0010](../decisions/0010-at-least-once-delivery.md).
실행 중에는 Swagger UI(`http://localhost:8080/swagger-ui.html`)에서도 볼 수 있다.

## POST /api/v1/gps

| 항목 | 값 |
|---|---|
| 헤더 | `Content-Type: application/json`, `X-Api-Key: <COLLECTOR_API_KEY>` |
| 본문 | GPS 레코드의 JSON 배열, 최대 1000건 (`roadstream.collector.max-batch-size`) |

### 레코드

| 필드 | 타입 | 규칙 | 거부 사유 |
|---|---|---|---|
| `vehicle_id` | 문자열 | `^[A-Za-z0-9_-]{1,64}$` | `INVALID_VEHICLE_ID` |
| `ts` | 문자열 | ISO 8601, 시간대 필수 (`+09:00` 또는 `Z`) | `INVALID_TIMESTAMP` |
| | | 수신 시각 + 60초 이하 | `FUTURE_TIMESTAMP` |
| | | 수신 시각 - 1시간 이상 | `TOO_OLD` |
| `lat` | 숫자 | -90\~90, 서비스 영역 37.40\~37.75 | `LAT_OUT_OF_RANGE`, `OUT_OF_AREA` |
| `lon` | 숫자 | -180\~180, 서비스 영역 126.70\~127.30 | `LON_OUT_OF_RANGE`, `OUT_OF_AREA` |
| `speed_kmh` | 숫자 | 0~250 | `SPEED_OUT_OF_RANGE` |
| `heading_deg` | 숫자 | 0~360 (360 은 0 으로 저장) | `HEADING_OUT_OF_RANGE` |

공통: 원소가 객체가 아니면 `NOT_AN_OBJECT`, 필드가 없거나 null 이면 `MISSING_FIELD`,
타입이 틀리면(숫자 자리에 `"37.5"`, `true` 등) `INVALID_TYPE`. 그 밖의 필드는 무시한다.
검사 순서는 필수 필드 → 타입 → 값 범위 → 시각이며, 처음 걸린 사유 하나만 돌려준다.

### 요청 예

```http
POST /api/v1/gps
X-Api-Key: ...
Content-Type: application/json

[
  {"vehicle_id":"V0001","ts":"2026-12-17T07:00:01.000+09:00","lat":37.557441,"lon":126.930054,"speed_kmh":63.6,"heading_deg":115.3},
  {"vehicle_id":"V0002","ts":"2026-12-17T07:00:01.000+09:00","lat":35.18,"lon":129.08,"speed_kmh":10,"heading_deg":0}
]
```

### 응답

| 상태 | 본문 | 클라이언트 행동 |
|---|---|---|
| **202** | `{"accepted":1,"rejected":1,"errors":[{"index":1,"reason":"OUT_OF_AREA","field":"lat,lon"}]}` | 끝. 거부분은 재전송하지 않는다 |
| 400 | `{"error":"MALFORMED_JSON","message":...}` | 중단 |
| 401 | `{"error":"UNAUTHORIZED","message":...}` | 중단 |
| 413 | `{"error":"BATCH_TOO_LARGE","message":...}` | 중단 (배치를 줄인다) |
| 503 | `{"error":"KAFKA_UNAVAILABLE",...}` + `Retry-After: 5` | 기다렸다 같은 배치 재전송 |

202 는 정상 레코드가 모두 Kafka 에 저장 확인된 뒤에만 나간다. 재전송 때문에 중복이 생길 수 있으며
하류에서 `(vehicle_id, event_ts_ms)` 로 제거한다.

## Kafka 출력

| 토픽 | 키 | 레코드 타임스탬프 | 값 |
|---|---|---|---|
| `gps.raw.v1` | vehicle_id | 측정 시각 | `{"schema_version":1,"vehicle_id","event_ts_ms","received_ts_ms","lat","lon","speed_kmh","heading_deg"}` |
| `gps.invalid.v1` | vehicle_id (없으면 null) | 수신 시각 | `{"schema_version":1,"received_ts_ms","reason","field","detail","raw":<원본>}` |

## 운영 엔드포인트

| 경로 | 내용 |
|---|---|
| `/actuator/health` | 전체 상태 (Kafka 클러스터 ID·브로커 수 포함) |
| `/actuator/health/liveness`, `/readiness` | 프로브. readiness 는 Kafka 연결 포함 |
| `/actuator/prometheus` | 지표 |

주요 지표: `roadstream_gps_received_total`, `roadstream_gps_accepted_total`, `roadstream_gps_rejected_total{reason}`,
`roadstream_gps_dlq_failed_total`, `roadstream_gps_arrival_delay_ms`(도착 지연 분포), `roadstream_gps_batch_size`,
`roadstream_kafka_publish_seconds`(배치 저장 확인 시간), `http_server_requests_seconds`.
