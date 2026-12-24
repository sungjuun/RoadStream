# simulator — 도로망 준비 + 가상 차량 GPS 시뮬레이터

OpenStreetMap 에서 서울 마포구 간선도로망을 받아 링크 테이블로 만들고,
가상 차량 N대가 그 위를 달리며 1초마다 GPS 를 생성한다.
GPS 에는 위치 오차·신호 끊김·지연 도착 노이즈가 섞이고, 시간대별 정체를 재현할 수 있다.
맵매칭·집계 정확도를 재기 위한 정답(truth) 데이터도 함께 출력한다.

설계 설명: [docs/design/simulator.md](../docs/design/simulator.md) ·
의사결정 기록: [docs/decisions/](../docs/decisions/)

## 설치

Python 3.11 이상. `simulator/` 폴더에서 (PowerShell 기준):

```powershell
cd simulator
python -m venv .venv
.\.venv\Scripts\python -m pip install -e ".[dev]"
```

이후 명령은 `.\.venv\Scripts\python` 대신, 가상환경을 켠 뒤(`.\.venv\Scripts\Activate.ps1`) `python` 으로 써도 된다.

이렇게 설치하면 라이브러리는 그날의 최신판이 깔린다. 테스트를 통과한 버전으로 똑같이 맞추려면 끝에 `-c constraints.txt` 를 붙인다
(Python 3.12 이상).

## 실행

모든 명령은 `simulator/` 폴더에서 실행한다 (설정의 상대경로 기준).

```powershell
# 1) 도로망 받기 — 최초 1회. Overpass API 호출로 1~2분, 이후에는 data/cache 캐시로 수 초
.\.venv\Scripts\python -m roadstream_sim build-network

# 2) GPS 생성 — 기본: 차량 100대, 07:00부터 60분, 노이즈 default (약 10초)
.\.venv\Scripts\python -m roadstream_sim run

# 3) 지도 만들기 → data/output/map.html 을 브라우저로 연다
.\.venv\Scripts\python -m roadstream_sim render
start data\output\map.html
```

자주 쓰는 `run` 옵션 (설정 파일 값을 덮어쓴다):

| 옵션 | 예 | 설명 |
|---|---|---|
| `--vehicles` | `--vehicles 300` | 차량 수 |
| `--minutes` | `--minutes 10` | 출력 구간 길이(분) |
| `--start` | `--start 2026-12-17T18:00:00+09:00` | 시작 시각 (퇴근 정체 보기). `now` 는 현재 시각 |
| `--noise` | `--noise high` | 노이즈 프리셋 `none / low / default / high` |
| `--seed` | `--seed 7` | 난수 seed. 같으면 결과가 완전히 같다 |
| `--sink` | `--sink stdout` | 출력부 `jsonl / stdout / http` |
| `--mode` | `--mode realtime` | `realtime` 이면 1틱마다 실제 1초 대기 |
| `--out-dir` | `--out-dir data/output_high` | 출력 폴더 (`render --out-dir` 로 같은 폴더 지정) |

공통 옵션: `--config 다른설정.yaml`, `-v`(디버그 로그). 예: `python -m roadstream_sim --config my.yaml run`

[config/sudden.yaml](config/sudden.yaml) 은 간선도로 13곳이 저마다 2분 만에 막히는 1시간이다. 대표속도가 정체를 제때 따라가는지 잴 때
쓴다([aggregator/README.md](../aggregator/README.md) "정확도 평가").

### 수집기로 보내기 (2주차)

수집기(`collector/`)가 떠 있어야 한다. API 키는 저장소 루트 `.env` 의 `COLLECTOR_API_KEY` 를 자동으로 읽는다
(환경변수가 있으면 그쪽이 우선). 키를 설정 파일이나 명령줄에 쓰지 않는다.

```powershell
# 방법 1) 실시간 생성하며 전송 — 1틱마다 1초 대기, ts 가 '지금'이어야 수집기가 받는다
.\.venv\Scripts\python -m roadstream_sim run --sink http --mode realtime --start now --minutes 5

# 방법 2) 만들어 둔 gps.jsonl 다시 보내기 — 같은 입력을 반복할 수 있어 부하 측정·비교에 쓴다
.\.venv\Scripts\python -m roadstream_sim replay --speed 1        # 원래 속도
.\.venv\Scripts\python -m roadstream_sim replay --speed 10       # 10배속
.\.venv\Scripts\python -m roadstream_sim replay --speed max --batch-size 500   # 최대 처리량
```

`replay` 는 끝나면 전송 건수, 수락/거부(사유별), 재시도 횟수, 요청 응답시간 p50/p95/p99, 초당 처리량을 JSON 으로 출력한다.

| 옵션 | 기본 | 설명 |
|---|---|---|
| `--speed` | 1 | 배속 `1, 10 …` 또는 `max`(대기 없음) |
| `--batch-size` | 100 | 요청당 레코드 수 (최대 1000) |
| `--retime` | auto | ts 다시 쓰기. `shift`: 첫 레코드를 지금으로 평행이동 / `now`: 보내는 순간 기준(지연 정도만 유지) / `none` / `auto`: 1배속이면 shift, 아니면 now |
| `--limit` | - | 앞에서 N줄만 |
| `--file`, `--url` | 설정값 | 보낼 파일, 수집 API 주소 |

ts 를 다시 쓰는 이유: 수집기는 수신 시각보다 1시간 넘게 과거이거나 60초 넘게 미래인 ts 를 거부한다.
파일의 원래 시각(예: 07:00)을 그대로 보내면 모두 `TOO_OLD` 가 된다.
gps.jsonl 의 줄 순서가 곧 도착 순서라서, 지연 도착(순서 뒤바뀜)은 replay 에서도 그대로 재현된다.

전송 규칙: 503·429·연결 실패는 `Retry-After`(없으면 지수 백오프)만큼 기다렸다가 **같은 배치를** 재시도하고,
400·401·413 은 다시 보내도 같으므로 바로 멈춘다. 재시도로 생기는 중복은 하류에서 `(vehicle_id, ts)` 로 제거한다.

테스트:

```powershell
.\.venv\Scripts\python -m pytest
```

## 출력 파일

| 파일 | 내용 |
|---|---|
| `data/network/links.geojson` | 링크 테이블 (LineString, WGS84) |
| `data/network/nodes.geojson` | 노드 (교차로·끝점) |
| `data/network/network_meta.json` | 도로망 통계 (링크 수, 등급별 분포, 제한속도 출처 등) |
| `data/output/gps.jsonl` | 단말이 보내는 GPS. **줄 순서 = 도착 순서** (지연 도착 때문에 `ts` 가 뒤섞일 수 있음) |
| `data/output/truth.jsonl` | 같은 차량·시각의 정답 (실제 위치, 링크, 끊김·지연 여부) |
| `data/output/run_meta.json` | 실행 통계, 사용한 설정 전체, 정체 규칙마다 걸린 링크 |
| `data/output/map.html` | 도로망·정체 구간·표본 차량 궤적 지도 |

`data/` 는 git 에 올리지 않는다 (명령으로 언제든 다시 만들 수 있다).

### 링크 (`links.geojson` 의 properties)

| 필드 | 설명 |
|---|---|
| `link_id` | `"{시작노드}-{끝노드}-{key}"` (OSM 노드 ID 기반, 재빌드해도 유지) |
| `u`, `v` | 시작/끝 노드 ID (OSM node id) |
| `highway` | 도로 등급 (trunk, primary, secondary, tertiary, *_link …) |
| `name` | 도로명 (없으면 null) |
| `length_m` | 길이(m, 측지 거리) |
| `speed_limit_kmh` | 제한속도 |
| `speed_limit_source` | `osm`(태그 값) / `default`(등급별 기본값) |
| `oneway` | 일방통행 여부 (양방향 도로는 방향별로 링크 2개) |
| `signal_offsets_m` | 링크 시작부터 신호 정지선까지 거리 목록 |
| `osm_way_ids` | 이 링크를 이루는 OSM way ID |

### GPS 레코드 (`gps.jsonl`)

```json
{"vehicle_id":"V0001","ts":"2026-12-17T07:00:01.000+09:00","lat":37.557441,"lon":126.930054,"speed_kmh":63.6,"heading_deg":115.3}
```

`ts` 는 측정 시각(ISO 8601, KST). `heading_deg` 는 북=0 시계방향. 저속(5 km/h 미만)에서는 방향값이 무작위다.

### 정답 레코드 (`truth.jsonl`)

```json
{"vehicle_id":"V0001","ts":"...","true_lat":37.5574412,"true_lon":126.930054,"link_id":"9282595667-9283051948-0","offset_m":312.67,"true_speed_kmh":63.6,"true_heading_deg":115.3,"dropped":false,"delay_s":0.0}
```

`dropped=true` 이면 그 시각의 GPS 는 없다(신호 끊김). `delay_s>0` 이면 그만큼 늦게 도착했다.

## 설정 ([config/default.yaml](config/default.yaml))

| 구역 | 항목 | 기본값 | 설명 |
|---|---|---|---|
| network | `place` | Mapo-gu, Seoul, South Korea | 도로망 범위 (Nominatim 지명) |
| | `highway_include` | 간선도로 + 램프 | 포함할 OSM 도로 등급. `residential` 추가 시 주거지 도로 포함 |
| | `default_speed_kmh` | trunk 80, primary 60, secondary·tertiary 50 … | maxspeed 태그 없을 때 등급별 기본값 |
| | `assume_intersection_signals` | true | 일반도로 교차로에 신호가 있다고 가정 (OSM 신호 태그가 드묾) |
| simulation | `vehicles` | 100 | 차량 수 (항상 이 수 유지: 도착하면 새 목적지로 출발) |
| | `start` / `minutes` | 07:00 / 60 | 가상 시계 시작 시각, 출력 구간 길이 |
| | `warmup_s` | 120 | 출력 전 예열 (정지 출발 왜곡 제거) |
| | `tick_s` | 1.0 | GPS 주기 |
| | `seed` | 42 | 재현용 seed |
| | `mode` | fast | `fast` / `realtime` |
| driver | `speed_factor` | [0.8, 1.05] | 제한속도 대비 운전자 성향 |
| | `max_accel_ms2` / `max_decel_ms2` | 2.5 / 3.0 | 가감속 한계 |
| | `signal_red_prob` / `signal_wait_s` | 0.4 / [5, 60] | 적신호 확률, 대기 시간 |
| trip | `min_trip_m` | 1000 | 출발지-목적지 최소 직선거리 |
| congestion | `ramp_minutes` | 10 | 정체가 서서히 생기고 풀리는 시간 |
| | `rules` | 마포대로·강변북로 출근, 월드컵북로·강변북로 퇴근, 홍대 야간 | 아래 참고 |
| noise | `preset` | default | `none / low / default / high` |
| | `overrides` | {} | 프리셋 위에 개별 값 덮어쓰기 |
| output | `sink` | jsonl | `jsonl / stdout / http` |
| | `http_url` / `http_batch_size` | localhost:8080/api/v1/gps / 100 | `http` 일 때 (2주차 수집기) |
| | `http_api_key_env` | COLLECTOR_API_KEY | API 키를 읽을 환경변수 이름 (없으면 루트 `.env`) |
| | `http_timeout_s` / `http_retries` | 10 / 5 | 요청 시간 제한, 재시도 횟수 |
| render | `sample_vehicles` | 10 | 지도에 궤적을 그릴 차량 수 |

### 정체 규칙

```yaml
congestion:
  ramp_minutes: 10
  rules:
    - name: 출근길 마포대로
      time: "07:30-09:00"          # 정체가 최대인 구간. 앞뒤 ramp 동안 서서히 변함. 자정 넘김 가능
      select: { name_contains: [마포대로] }
      speed_factor: 0.35           # 목표속도 배율 (0~1)
```

`select` 항목: `link_ids`, `name_contains`, `highway`, `bbox: [min_lon, min_lat, max_lon, max_lat]`.
항목끼리는 AND, 한 항목 안의 값끼리는 OR, 비우면 전체 링크. 겹치는 규칙은 가장 낮은 배율을 쓴다.

### 노이즈 프리셋

| 항목 | none | low | default | high |
|---|---|---|---|---|
| `position_error_m` (차량별 평균 위치 오차) | 0 | 3~6 | 5~15 | 10~25 |
| `position_rho` (오차 시간 상관) | 0.9 | 0.9 | 0.9 | 0.9 |
| `speed_sigma_kmh` / `heading_sigma_deg` | 0 / 0 | 1 / 5 | 1 / 5 | 2 / 10 |
| `dropout_start_prob` / `dropout_duration_s` | 0 | 0.0005 / 5~30 | 0.002 / 5~30 | 0.005 / 10~60 |
| `delay_prob` / `delay_s` | 0 | 0.002 / 5~120 | 0.01 / 5~120 | 0.05 / 5~120 |

예) 기본 프리셋에서 지연만 늘리기: `noise: { preset: default, overrides: { delay_prob: 0.05 } }`

## 코드 구성

```
src/roadstream_sim/
├─ cli.py               명령 진입점
├─ config.py            설정 모델·검증·노이즈 프리셋
├─ network/build.py     OSM → 링크 테이블 (신호 위치 포함)
├─ network/model.py     Link, 좌표 변환, RoadNetwork(경로 탐색)
├─ network/speed_limit.py  maxspeed 해석, 등급 기본값
├─ traffic/congestion.py   시간대 정체 규칙
├─ vehicle/trip.py      출발지·목적지, 최단경로
├─ vehicle/motion.py    1초 단위 이동, 가감속, 신호 대기
├─ gps/noise.py         GPS 관측 노이즈
├─ sink/                출력부 (jsonl, stdout, http: 배치·재시도·API 키)
├─ replay.py            gps.jsonl → 수집기 재전송 (배속, ts 다시 쓰기)
├─ env.py               비밀값 읽기 (환경변수 → 루트 .env)
├─ engine.py            시뮬레이션 루프, 지연 도착 처리
└─ render.py            HTML 지도
```
