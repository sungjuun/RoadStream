# infra — 로컬 실행, 감시, 자동 검사

| 폴더 | 내용 |
|---|---|
| `docker-compose.yml` | 모든 서비스. 띄우는 방법은 [저장소 README](../README.md) 의 "한 번에 띄우기"에 있다 |
| `db/` | PostgreSQL 표 만들기, 도로망 적재, API 키 발급 함수 |
| `ci/` | 자동 검사에서 전체가 흐르는지 보는 스크립트 |
| `prometheus/` | 지표 모으기, 경보 규칙(`rules/`)과 그 시험(`tests/`) |
| `grafana/` | 감시 화면(`dashboards/`)과 데이터 연결(`provisioning/`) |

```
수집기 · 맵매칭 · 집계 · 제공 API  /actuator/prometheus ─┐ 15초마다
Kafka UI (소비자 그룹의 LAG)       /metrics ────────────┴▶ Prometheus ─┬▶ 경보 규칙
                                                          (15일 보관)  └▶ Grafana 화면
```

설계 결정: [0024 감시와 경보](../docs/decisions/0024-monitoring-and-alerts.md)

## 감시 화면

http://localhost:3001 을 연다. 보는 것은 로그인 없이 된다. 맨 위에 울리는 경보가 나오고, 그 아래로 여섯 가지 물음에 차례로 답한다.

![감시 화면. 맨 위에 울리는 경보가 있고, 경보가 울린 시간은 그래프마다 붉게 칠해진다](../docs/images/monitoring.png)

고장 시험 때의 화면이다(아래의 마지막 두 물음은 그 뒤에 더했다). Redis 를 멈춘 지 90초가 지나 "서비스 죽음"이 울리고 있고, 응답은 하나도 실패하지 않았다. 앞의 붉은 곳들은 집계를
죽였을 때와 PostgreSQL 을 멈췄을 때다.

| 물음 | 보는 것 | 평소 (차량 1,000대) |
|---|---|---|
| 값이 제때 나오는가 | 제공 API 가 내주는 구간이 끝난 지 얼마나 됐는지, 값이 있는 링크 수 | 70\~375초, 690\~725개 |
| 어디가 밀리는가 | 단계마다 초당 처리한 점, 아직 처리하거나 저장하지 못한 양(LAG) | 세 단계 모두 965개, 맵매칭 1천·집계 4천쯤까지, 저장 6 |
| 버려지는 점이 있는가 | 수집기가 거절하거나(이유별) Kafka 에 저장하지 못한 점, 맵매칭과 집계가 버린 점 | 0 |
| 제공 API 가 잘 응답하는가 | 초당 요청, 응답 시간, 실패 비율, 스레드 | 실패 0% |
| 이력이 제때 정리되는가 | 이력을 저장할 표가 남은 날, 지우지 못한 달, 저장하지 않은 값 | 28\~62일, 0, 0 |
| 누가 얼마나 부르는가 | 이용자(키 이름)마다 초당 요청, 받지 않은 요청, 한도를 넘어 막힌 주소의 수 | 막힌 주소 0 |

경보가 울린 시간은 모든 그래프에 붉게 칠해진다. 붉은 곳에서 어느 선이 먼저 꺾였는지 보면 원인을 찾기 쉽다.

화면을 고칠 때는 `admin` 과 `.env` 의 `GRAFANA_ADMIN_PASSWORD` 로 로그인해 고친 뒤, 내보내기(Export)로 받은 JSON 을
`grafana/dashboards/roadstream.json` 에 덮어쓴다. 15초 안에 http://localhost:3001/d/roadstream 에 반영된다.
파일이 원본이라 화면에서 바로 저장할 수는 없다.

## 경보

1분 이어져야 울리고(지난 달을 못 지운 것만 3시간), 문제가 사라지면 저절로 풀린다. 지금은 화면에만 띄우고 메시지로 보내지는 않는다.

| 경보 | 종류 | 울리는 때 | 먼저 볼 것 |
|---|---|---|---|
| 값이 오래됨 | 증상 | 차는 위치를 보내는데, 내주는 구간이 끝난 지 400초가 넘었다 | 함께 울린 원인 경보. 없으면 "어디가 밀리는가"에서 먼저 내려간 단계 |
| API 이상 | 증상 | 제공 API 나 수집기의 응답이 1% 넘게 실패하거나, 100번 중 1번이 0.5초 넘게 걸린다 | `docker logs roadstream-api` 또는 `roadstream-collector`. 수집기만 실패하면 Kafka |
| 여러 주소가 막힘 | 증상 | 접속 주소 3곳 이상이 함께 한도를 넘어 429 를 받는다 | 감시 화면의 "누가 얼마나 부르는가". 이용자가 늘었으면 한도를 올린다 |
| 서비스 죽음 | 원인 | 지표를 가져오지 못한다. Kafka 는 LAG 이 사라진 것으로, Redis 는 제공 API 가 읽지 못하는 것으로 안다 | `docker logs roadstream-<이름>` 으로 이유를 보고 `docker start` |
| 저장이 밀림 | 원인 | Redis 나 PostgreSQL 에 쓰지 못한 값이 50개를 넘었다 | 그 저장소가 떠 있는지. 되살리면 밀린 값을 저절로 마저 저장한다 |
| 키 목록이 오래됨 | 원인 | 제공 API 가 1분 넘게 API 키 목록을 읽지 못했다. 그 사이에 없앤 키가 계속 통한다 | PostgreSQL, `docker logs roadstream-api` |
| 이력 표 관리 실패 | 원인 | 이력을 저장할 표가 25일 치 아래로 남았거나, 보존 기간이 지난 달을 3시간 넘게 지우지 못했다 | `docker logs roadstream-aggregator`. 앞의 것은 남은 날 안에 고쳐야 저장이 멈추지 않는다 |
| 처리가 밀림 | 원인 | 맵매칭이나 집계가 처리하지 못한 점이 30,000개를 넘었다 | 멈췄으면 다시 띄운다. 떠 있으면 들어오는 양이 처리할 수 있는 양을 넘은 것이다 |

Kafka 가 멈추면 차가 다니는 동안에는 수집기의 "API 이상"이 먼저 울린다. Kafka UI 는 Kafka 에 붙지 못해도 90초쯤은 마지막 LAG 을
그대로 내보내 화면에서는 멀쩡해 보인다. 그 뒤로는 LAG 이 사라지는데, 이때 "서비스 죽음"이 `kafka` 라는 이름으로 울린다.

Redis 가 멈춰도 제공 API 는 마지막 값을 계속 주므로 지도와 응답은 멀쩡하다. 다음 구간이 나올 때까지(최대 5분) 되살리면 이용자는 모른다.

규칙의 문장과 그때 볼 것은 http://localhost:9091/alerts 에서도 볼 수 있다.

## 경보 규칙 시험

지표가 어떻게 움직이면 언제 울리고 언제 울리지 않아야 하는지를 [prometheus/tests/roadstream.yml](prometheus/tests/roadstream.yml) 에
적어 두고 Prometheus 에 들어 있는 `promtool` 로 확인한다. 규칙을 고치면 저장소 루트에서 돌린다 (1초).

```powershell
docker run --rm -v "${PWD}/infra/prometheus:/etc/prometheus:ro" --entrypoint promtool prom/prometheus:v3.14.0 test rules /etc/prometheus/tests/roadstream.yml
```

띄워 둔 Prometheus 에는 다시 시작해야 반영된다: `docker restart roadstream-prometheus`

## 자동 검사

GitHub 에 올릴 때마다 [.github/workflows/ci.yml](../.github/workflows/ci.yml) 이 빈 리눅스 컴퓨터에서 처음부터 확인한다.
main 에 올릴 때, PR 을 열거나 고칠 때, 매주 월요일 아침에 돌고, 저장소의 Actions 탭에서 손으로 돌릴 수도 있다.
모두 통과하는 데 5분쯤 걸린다([재 본 값](../docs/metrics.md)).
설계 결정: [0029 자동 검사](../docs/decisions/0029-continuous-integration.md), [0030 권한과 남이 만든 코드](../docs/decisions/0030-ci-permissions.md),
[0031 전체 흐름](../docs/decisions/0031-end-to-end-check.md), [0032 이미지와 저장해 둔 라이브러리](../docs/decisions/0032-saved-libraries-in-images.md)

| 검사 | 보는 것 | 실패하면 먼저 볼 것 |
|---|---|---|
| Java 테스트 (모듈마다) | 모듈의 테스트 전부. Kafka, PostGIS, Redis 는 테스트가 스스로 띄운다 | 실행 화면 아래의 `test-report-<모듈>`. 받아서 `index.html` 을 연다 |
| 시뮬레이터 테스트 | `pytest`. 라이브러리는 `simulator/constraints.txt` 의 버전으로 맞춘다 | 로그 |
| 설정 검사 | compose 파일(부하 측정용까지), 경보 규칙과 그 시험, 감시 화면 JSON, 워크플로 문법 | 실패한 단계의 이름 |
| 이미지 빌드와 전체 흐름 | 이미지 다섯 개를 처음부터 만들고(웹의 테스트가 여기서 돈다), 전체를 띄운 뒤 표본 GPS 를 보내 지도 주소에 속도가 나오는지, 키가 있어야 이력이 나오는지, 주소를 속여도 한도에 걸리는지 | 실패한 단계의 이름. 맨 아래에 컨테이너마다 마지막 로그가 있다 |

로그에 `429 Too Many Requests` 가 보이면 코드 탓이 아니다. 라이브러리 저장소(Maven Central)가 요청이 많은 인터넷 주소를 잠깐 막은 것이고,
빌린 컴퓨터는 그 주소를 다른 사람들과 함께 쓴다. 실행 화면의 Re-run jobs → Re-run failed jobs 로 그 작업만 다시 돌린다.
이런 일을 줄이려고 Java 테스트와 이미지 만들기는 앞선 실행이 받아 저장해 둔 것(캐시)을 꺼내 쓴다. 캐시가 이상하면 Actions 탭의 Caches 에서
지운다. 매주 월요일의 실행과 손으로 돌리는 실행은 이미지가 라이브러리까지 새로 받는다. Dockerfile 을 고쳤으면 손으로 한 번 돌려 본다.

비밀값은 쓰지 않는다. compose 가 요구하는 값은 `.env.example` 의 예시 값으로 채운다. 새 변수를 필수로 더하면 거기에도 적어야 통과한다.

올리기 전에 이 PC 에서 돌려 보는 방법: 테스트는 모듈마다 README 에, 경보 규칙은 위에 있다. 워크플로를 고쳤으면 저장소 루트에서:

```powershell
docker run --rm --network none -v "${PWD}:/repo:ro" -w /repo rhysd/actionlint:1.7.12
```

전체 흐름은 이렇게 돌린다. 컨테이너 이름이 같아 함께 띄울 수 없으니 개발용을 먼저 내린다. 볼륨은 따로(`roadstream-check`)라서 개발용
데이터는 그대로다. `simulator/` 의 도로망(`build-network`)이 있어야 한다.

```powershell
docker compose -p roadstream-check --env-file .env -f infra/docker-compose.yml up -d --build --wait
python infra/ci/flow_check.py
docker compose -p roadstream-check --env-file .env -f infra/docker-compose.yml down -v
```
