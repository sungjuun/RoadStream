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
