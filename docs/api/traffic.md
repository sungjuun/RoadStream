# 제공 API (api) v1

설계 근거: [ADR 0022](../decisions/0022-traffic-api.md), [0025](../decisions/0025-response-cache.md), [0035](../decisions/0035-api-access.md), 값의 뜻: [0018](../decisions/0018-representative-speed.md), [0019](../decisions/0019-when-to-publish.md), [0027](../decisions/0027-probe-share.md).
실행 중에는 Swagger UI(`http://localhost:8084/swagger-ui.html`)에서도 볼 수 있다.

모든 시각은 ISO 8601 이고 응답은 한국 시간(`+09:00`)이다. 속도는 km/h, 거리는 m 다.

## 키와 한도

발급받은 키를 `X-Api-Key` 헤더에 넣는다. 발급 방법은 [api/README.md](../../api/README.md) 의 "API 키"에 있다.

| | 키 없이 | 키로 |
|---|---|---|
| `/api/v1/links`, `/api/v1/speeds/latest` | 됨 | 됨 |
| `/api/v1/links/{link_id}/speeds` | 401 | 됨 |
| 한도 | 접속 주소마다 초당 5번, 몰아서 50번 | 키마다 초당 50번, 몰아서 100번 |

한도를 넘으면 429 를 준다. `Retry-After`(초)만큼 기다렸다가 다시 요청한다.

## GET /api/v1/links

모든 도로 링크의 모양과 이름. GeoJSON(`application/geo+json`)이라 지도 라이브러리에 그대로 넣을 수 있다.
거의 바뀌지 않으므로 한 번만 받는다. `ETag` 를 주므로 `If-None-Match` 로 다시 물으면 바뀌지 않았을 때 304 를 준다.

```json
{"type":"FeatureCollection","features":[
  {"type":"Feature",
   "geometry":{"type":"LineString","coordinates":[[126.898955,37.556104],[126.898913,37.556142]]},
   "properties":{"link_id":"355129296-2374750053-0","name":"월드컵로","road_type":"ARTERIAL","length_m":592.1,"speed_limit_kmh":50.0}}]}
```

| 필드 | 뜻 |
|---|---|
| `geometry` | 진행 방향 순서의 좌표 (경도, 위도). 왕복 도로는 방향마다 링크가 따로 있다 |
| `link_id` | 링크 ID. 속도와 잇는 열쇠 |
| `name` | 도로 이름. 없으면 null |
| `road_type` | `EXPRESSWAY` 도시고속도로, `RAMP` 도시고속도로 연결로, `ARTERIAL` 간선도로. 소통 등급의 기준이 다르다 |

## GET /api/v1/speeds/latest

가장 최근에 공개된 5분 구간의 모든 링크 속도. 구간이 끝나고 70초쯤 뒤부터 나온다. 5분마다 바뀌고, 처음 1분쯤은 늦게 온 점 때문에
값이 조금 고쳐질 수 있다. `ETag` 를 주므로 `If-None-Match` 로 다시 물으면 바뀌지 않았을 때 본문 없이 304 를 준다. 브라우저는 저절로 그렇게 묻는다.

```json
{"window_start":"2026-12-23T13:00:00+09:00","window_end":"2026-12-23T13:05:00+09:00",
 "links":[{"link_id":"355129296-2374750053-0","speed_kmh":23.4,"level":"SLOW","vehicle_count":7,"point_count":183}]}
```

| 필드 | 뜻 |
|---|---|
| `window_start`, `window_end` | 속도를 낸 구간. 최근 1시간 안에 공개된 값이 없으면 둘 다 null 이고 `links` 는 비어 있다 |
| `links` | 값이 있는 링크만 담는다. **여기 없는 링크는 지나간 차가 없어 "정보 없음"이다** |
| `speed_kmh` | 대표속도 (0.1km/h 단위). 집계에 GPS 를 보내는 차가 일부라고 설정했으면(`PROBE_SHARE` 가 1보다 작으면), 점이 적은 링크의 값은 신호에 서 있던 시간을 앞 30분에서 빌려 낸 것이다 |
| `level` | `SMOOTH` 원활, `SLOW` 서행, `CONGESTED` 정체 |
| `vehicle_count` | 이 구간에 지나간 차량 수. 빌려 온 앞 구간의 차는 세지 않는다. 1~2대면 실제와 많이 다를 수 있다 |
| `point_count` | 이 구간의 GPS 점 수. 마찬가지로 앞 구간의 점은 세지 않는다 |

집계나 저장소가 멈추면 마지막으로 내주던 구간을 최대 1시간까지 계속 주므로, `window_end` 가 지금보다 한참 전인지 확인한다.
새 구간의 링크가 모이는 동안에는 앞 구간을 준다. 집계가 공개하는 도중에 멈추면 드물게 일부 링크만 담길 수 있다.

## GET /api/v1/links/{link_id}/speeds?from=&to=

링크 하나의 이력. 시작 시각이 `from` 이상 `to` 미만인 구간을 시각 순서로 준다. 한 번에 최대 24시간. 키가 있어야 한다.
이력은 이번 달까지 쳐서 13개월 보관한다. 그보다 오래된 기간을 물으면 빈 목록을 준다.
`from`, `to` 에는 시간대가 있어야 한다(`+09:00` 또는 `Z`).

```bash
curl -H "X-Api-Key: rs_..." "http://localhost:8085/api/v1/links/355129296-2374750053-0/speeds?from=2026-12-23T09:00:00%2B09:00&to=2026-12-23T10:00:00%2B09:00"
```

```json
{"link_id":"355129296-2374750053-0",
 "speeds":[{"window_start":"2026-12-23T09:00:00+09:00","speed_kmh":31.4,"level":"SMOOTH","vehicle_count":4,"point_count":96}]}
```

지나간 차가 없던 구간은 빠져 있다.

## 오류

본문은 `{"error":"...","message":"..."}` 이다.

| 상태 | `error` | 뜻 |
|---|---|---|
| 400 | `INVALID_PERIOD` | `from`, `to` 가 없거나, 시간대가 없거나, 순서가 뒤바뀌었거나, 24시간을 넘는다 |
| 401 | `UNAUTHORIZED` | 키가 있어야 하는 주소인데 없거나, 키가 틀렸거나, 없앤 키다 |
| 404 | `LINK_NOT_FOUND` | 지금 도로망에 없는 링크 |
| 429 | `TOO_MANY_REQUESTS` | 한도를 넘었다. `Retry-After`(초)만큼 기다렸다가 다시 요청한다 |
| 503 | `STORE_UNAVAILABLE` | 저장소에서 읽지 못했다. `Retry-After`(초)만큼 기다렸다가 다시 요청한다. 최신 속도는 API 를 막 띄워 아직 한 번도 읽지 못했을 때만 그렇다 |

## 운영 엔드포인트

8084 포트에서만 보인다. 지도 주소(8085)로는 나가지 않는다.

| 경로 | 내용 |
|---|---|
| `/actuator/health` | 전체 상태 (Redis, PostgreSQL 포함) |
| `/actuator/health/liveness`, `/readiness` | 프로브. 저장소 하나가 멈춰도 나머지 요청은 되므로 readiness 에 저장소를 넣지 않는다 |
| `/actuator/prometheus` | 지표. `http_server_requests_seconds` 로 요청 수와 응답 시간을 본다 |
