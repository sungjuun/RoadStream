# 0007. 수집기 기술 스택: Java 17 + Spring Boot 4.2 (Spring MVC)

- 날짜: 2026-12-17
- 상태: 채택

## 배경
CLAUDE.md 의 주 언어 예시는 "Java 17 + Spring Boot 3" 이다. 2026-12 현재 start.spring.io 는
Boot 4.x 만 제공하고, 3.x 는 오픈소스 지원이 끝나 가는 중이다.
요청 처리 방식도 골라야 한다: 동기(Spring MVC) 또는 비동기(WebFlux).

## 선택지
| | 장점 | 단점 |
|---|---|---|
| Boot 3.5 | 자료가 가장 많다 | Initializr 에서 바로 만들 수 없고, 곧 지원 종료. 새로 시작하는 프로젝트에 맞지 않음 |
| **Boot 4.2** | 현재 버전. Jackson 3, Spring Framework 7 | Boot 3 자료와 패키지 이름이 일부 다르다 (예: `tools.jackson`, `org.springframework.boot.health`) |
| MVC (서블릿, 요청당 스레드) | 코드가 단순, 디버깅·테스트 쉬움 | 동시 연결이 아주 많으면 스레드 수가 한계 |
| WebFlux (논블로킹) | 적은 스레드로 많은 연결 | 코드·디버깅 난이도 높음, 이 규모에선 이득 없음 |

## 결정
**Java 17 + Spring Boot 4.2.0 + Spring MVC**, 빌드는 Gradle Kotlin DSL(wrapper 9.x).

## 이유
- 새 프로젝트를 지원 종료가 다가오는 버전으로 시작할 이유가 없다.
  CLAUDE.md 의 "Boot 3" 은 [예)] 로 적힌 자리표시였다.
- 수집기 부하: 차량 100대 × 1Hz 를 100건씩 묶으면 초당 1~수 회 요청이다. 수천 대로 늘려도
  요청 수는 초당 수십 회라 MVC 스레드 풀(기본 200)로 충분하다.
  병목은 HTTP 가 아니라 Kafka 저장 확인 대기인데, 이것은 배치 안에서 비동기로 모아 기다린다(0010).
- Java 21 의 가상 스레드를 쓰면 MVC 의 스레드 한계도 풀리지만, 목표 버전이 17 이라 쓰지 않는다.
  필요해지면 `spring.threads.virtual.enabled` 한 줄로 켤 수 있어 이전 비용이 작다.
