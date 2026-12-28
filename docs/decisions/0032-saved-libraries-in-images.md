# 0032. 이미지도 저장해 둔 라이브러리로 만들고, 매주 한 번은 새로 받는다

- 날짜: 2026-12-28
- 상태: 채택

## 배경
Java 테스트는 받은 라이브러리를 저장해 두고 다시 쓰는데([0029](0029-continuous-integration.md)), 이미지는 처음부터 만들어지는지 보려고 늘 새로
받게 두었다([0031](0031-end-to-end-check.md)). 그랬더니 main 에 합친 첫 실행에서 이미지 작업이 `429 Too Many Requests` 로 실패했다.
그때까지 이미지 작업 열세 번 가운데 한 번이다.

이미지 작업이 유독 잘 걸릴 만하다. Maven Central 은 인터넷 주소마다 요청 수를 제한하는데, 이 작업은 모듈 네 개가 한 주소에서 1,750번쯤을
한꺼번에 요청한다. Java 테스트 작업은 모듈마다 컴퓨터가 달라서 주소도 나뉜다.

코드가 멀쩡해도 실패하는 검사는 믿지 않게 된다. 정말 고장 났을 때도 "또 그거겠지" 하고 넘긴다.

## 선택지
1. 그대로 두고, 실패하면 다시 돌린다
2. 실패하면 알아서 여러 번 더 해 보게 한다: Maven Central 이 답이 아니라고 [적어 두었다](https://central.sonatype.org/faq/429-error/)
3. 다른 저장소(거울)에서 받는다: 구글이 두는 [거울](https://storage-download.googleapis.com/maven-central/index.html)은 공식으로 지원하는 제품이
   아니라고 적혀 있다
4. 만들어 둔 이미지 층을 저장해 두고 다시 쓴다: 가장 빠르지만 Dockerfile 이 처음부터 도는지는 보지 못한다
5. 저장해 둔 라이브러리를 읽기 전용으로 붙여 준다(`GRADLE_RO_DEP_CACHE`): Gradle 이 아직 시험 단계로 둔 기능이다
6. **저장해 둔 라이브러리를 복사해 넣는다**: Gradle 이 컨테이너를 쓸 때의 방법으로
   [안내한다](https://docs.gradle.org/9.9.4/userguide/dependency_caching.html). `caches/modules-2` 폴더는 다른 곳으로 옮겨도 된다

## 결정
main 에 올릴 때와 PR 에서는 Java 테스트가 저장해 둔 라이브러리를 이미지 빌드에 복사해 넣는다. 매주 월요일의 실행과 손으로 돌리는 실행은
넣지 않고 모두 새로 받는다.

- Dockerfile 에 빈 단계를 하나 둔다. 평소에는 빈 폴더를 복사할 뿐이라 이 PC 에서 만드는 방법과 결과는 전과 같다

  ```dockerfile
  FROM scratch AS saved-libs
  ...
  COPY --from=saved-libs / /root/.gradle/caches/modules-2/
  ```
- 자동 검사만 [infra/ci/compose.yml](../../infra/ci/compose.yml) 을 겹쳐서 그 빈 단계를 저장해 둔 폴더로 바꿔 끼운다. Docker 는 같은 이름의
  단계가 있으면 바깥에서 준 폴더를 대신 [쓴다](https://docs.docker.com/reference/cli/docker/buildx/build/#build-context)
- 저장은 Gradle 의 `caches` 폴더를 통째로 하고, 이미지에는 그 안의 `modules-2` 만 넣는다

## 이유
- **보려던 것은 그대로 본다**: Dockerfile 의 모든 줄을 처음부터 돌린다. 건너뛰는 것은 라이브러리를 내려받는 일뿐이다.
- **저장해 둔 것이 가리는 문제는 매주 드러난다**: 저장해 둔 것이 있으면, 지금은 받을 수 없게 된 라이브러리가 섞여 있어도 통과한다. 그래서 한 주에
  한 번은 저장소를 처음 받은 사람과 똑같이 만들어 본다. Dockerfile 을 고쳤을 때는 Actions 탭에서 손으로 돌리면 바로 볼 수 있다.
- **두 작업이 같은 것을 쓴다**: 따로 저장하면 자리도 두 배로 들고, 무엇이 언제 바뀌는지도 두 번 따져야 한다.
- **통째로 저장한다**: `modules-2` 만 저장해 보니 Java 테스트가 모듈마다 10~25초쯤 느려졌다. Gradle 이 컴파일해 둔 빌드 스크립트가 그 바깥에 있어서
  매번 다시 만들기 때문이다. 이미지에는 그것까지 넣지 않는다. 옮겨도 된다고 안내하는 것은 `modules-2` 뿐이다.

## 주의
- 저장하는 쪽(Java 테스트)과 꺼내는 쪽(이미지 작업)은 이름과 경로가 글자까지 같아야 한다. 다르면 실패하지 않고 조용히 새로 받는다.
- 남이 보낸 PR 에서 저장한 것은 main 에 섞이지 않는다. PR 이 저장한 것은 그 PR 에서만
  [꺼낼 수 있다](https://docs.github.com/en/actions/reference/workflows-and-actions/dependency-caching#restrictions-for-accessing-a-cache).
- 빌드 파일을 고친 바로 다음 실행과 매주의 실행은 새로 받으므로 429 가 날 수 있다. 그 작업만 다시 돌린다.
- **빨라지지는 않는다**. 이미지를 만드는 시간은 거의 다 네 모듈이 CPU 네 개를 나눠 쓰며 계산하는 시간이다([측정](../metrics.md)).
