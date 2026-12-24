# 의사결정 기록 (ADR)

설계상 선택을 할 때마다 한 파일로 남긴다: 배경, 선택지, 결정, 이유, 결과.
번호는 순서대로 붙이고, 결정을 뒤집을 때는 기존 파일을 지우지 않고 새 기록에서 "대체함"을 밝힌다.

| 번호 | 제목 | 날짜 |
|---|---|---|
| [0001](0001-link-definition.md) | 링크 정의: OSM 단순화 그래프의 방향 엣지 | 2026-12-17 |
| [0002](0002-road-scope.md) | 도로 범위: 간선도로 + 최대 강연결 요소 | 2026-12-17 |
| [0003](0003-signal-locations.md) | 신호 위치: OSM 신호 + 일반도로 교차로 가정 | 2026-12-17 |
| [0004](0004-gps-noise-model.md) | GPS 노이즈 모델: AR(1) 위치 오차, 끊김, 지연 | 2026-12-17 |
| [0005](0005-virtual-clock-and-rng.md) | 가상 시계와 난수 스트림 분리 | 2026-12-17 |
| [0006](0006-network-storage-and-truth.md) | 도로망 저장 형식과 정답 데이터 분리 | 2026-12-17 |
| [0007](0007-collector-stack.md) | 수집기 기술 스택: Java 17 + Spring Boot 4.2 MVC | 2026-12-17 |
| [0008](0008-collector-api-contract.md) | 수집 API 계약: JSON 배열 배치 + 부분 수락 | 2026-12-17 |
| [0009](0009-kafka-message-format.md) | Kafka 메시지 형식: 키·타임스탬프·값 | 2026-12-17 |
| [0010](0010-at-least-once-delivery.md) | 전달 보장: at-least-once | 2026-12-17 |
| [0011](0011-invalid-record-dlq.md) | 불량 레코드 DLQ 보관 | 2026-12-17 |
| [0012](0012-load-test-method.md) | 부하 측정 방법: k6 고정 속도 전송, 수집기 CPU 고정 | 2026-12-23 |
| [0013](0013-map-matching-algorithm.md) | 맵매칭 알고리즘: HMM + 방향·속도·정지 위치 | 2026-12-23 |
| [0014](0014-when-to-decide.md) | 확정 시점: 30초 뒤에 한 번만 확정 | 2026-12-23 |
| [0015](0015-kafka-streams-exactly-once.md) | 맵매칭 실시간 처리: Kafka Streams, 메모리 상태, exactly-once | 2026-12-23 |
| [0016](0016-road-network-in-postgis.md) | 도로망: PostGIS 를 기준 데이터로, 맵매칭은 시작할 때 읽기 | 2026-12-23 |
| [0017](0017-matched-message-format.md) | 매칭 결과 형식: 링크와 링크 안의 위치 | 2026-12-23 |
| [0018](0018-representative-speed.md) | 대표속도: 5분 동안 매칭된 점 속도의 산술평균 | 2026-12-23 |
| [0019](0019-when-to-publish.md) | 공개 시점: 구간이 끝나고 60초 뒤, 늦은 점은 고쳐서 다시 공개 | 2026-12-23 |
| [0020](0020-rekey-and-delivery.md) | 링크별로 다시 나누기와 전달 보장: 집계는 exactly-once, 저장은 덮어쓰기 | 2026-12-23 |
| [0021](0021-speed-stores.md) | 대표속도 저장: 최신은 Redis, 이력은 PostgreSQL | 2026-12-23 |
| [0022](0022-traffic-api.md) | 제공 API: 링크 모양과 속도를 나눠 주고, 소통 등급은 서버가 정한다 | 2026-12-23 |
| [0023](0023-traffic-map.md) | 소통 상황 지도: 도로 모양은 한 번 받고, 30초마다 색만 바꾼다 | 2026-12-23 |
| [0024](0024-monitoring-and-alerts.md) | 감시와 경보: 이용자가 겪는 증상과 그 원인을 나눠 알린다 | 2026-12-23 |
| [0025](0025-response-cache.md) | 응답 캐시: 최신 속도의 응답을 API 가 미리 만들어 둔다 | 2026-12-23 |
| [0026](0026-borrow-stopped-time.md) | 표본이 적은 링크: 신호에 서 있던 시간만 앞 30분에서 빌린다 | 2026-12-24 |
| [0027](0027-probe-share.md) | GPS 를 보내는 차의 비율은 설정으로 받는다 | 2026-12-24 |
| [0028](0028-republish-later-windows.md) | 앞 구간이 바뀌면 그 구간에서 빌린 뒤 구간도 다시 낸다 | 2026-12-24 |
| [0029](0029-continuous-integration.md) | 자동 검사: 올릴 때마다 빈 컴퓨터에서 모두 돌린다 | 2026-12-24 |
