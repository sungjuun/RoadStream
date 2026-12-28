# 0033. 소스를 넣기 전에 빈 프로그램으로 한 번 만들어 라이브러리를 받아 둔다

- 날짜: 2026-12-28
- 상태: 채택

## 배경
Docker 는 Dockerfile 의 단계마다 결과(층)를 저장해 두고, 바뀐 단계부터 다시 돌린다. 그래서 Java 모듈 네 개의 Dockerfile 은 빌드 설정만 먼저
복사해 라이브러리를 받고, 소스는 그다음에 복사했다. 소스만 고쳤을 때 라이브러리를 다시 받지 않으려는 것이었고, 설명에도 그렇게 적어 두었다.

세어 보니 사실이 아니었다. 앞 단계에서 부르던 `gradlew dependencies` 는 라이브러리의 목록과 빌드 플러그인만 받는다. Gradle 은
[무엇이 필요한지 정하는 일과 파일을 받는 일을 나눠서 하고](https://docs.gradle.org/9.9.4/userguide/dependency_resolution.html), 파일은 컴파일하고 묶을 때
받는다. 그 일은 소스를 복사한 뒤에 있었다. 그래서 소스를 한 줄만 고쳐도 그 모듈의 라이브러리 파일 76~108개를 다시 받았다.

## 선택지
1. 그대로 둔다
2. 라이브러리 파일만 받는 작업을 `build.gradle.kts` 에 더하고 앞 단계에서 부른다: 받을 종류(컴파일할 때 쓰는 것, 실행할 때 쓰는 것, 컴파일을 돕는 것)를
   직접 적어야 한다. 나중에 종류가 늘 때 여기에 빠뜨리면 또 조용히 다시 받는다
3. 받은 것을 Docker 의 캐시 폴더에 남긴다(`RUN --mount=type=cache`): 빌드 설정을 고쳐도 새로 더한 것만 받는다. 대신 48시간 쓰지 않으면 Docker 가
   [지울 수 있고](https://docs.docker.com/build/cache/garbage-collection/)(보통 층은 60일), 자동 검사가 라이브러리를 넣어 주는
   자리([0032](0032-saved-libraries-in-images.md))를 가려서 그 방법도 다시 만들어야 한다
4. **소스를 넣기 전에 빈 프로그램으로 똑같이 한 번 만든다**

## 결정
앞 단계에서 아무 일도 하지 않는 클래스 하나로 `bootJar` 를 돌리고 결과는 지운다. 그다음 진짜 소스를 복사하고, 인터넷을 끊은 채로 같은 작업을 돌린다.

```dockerfile
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN mkdir -p src/main/java && echo 'class Empty { ... }' > src/main/java/Empty.java \
    && chmod +x gradlew && ./gradlew --no-daemon -q bootJar && rm -rf src build
COPY src src
RUN --network=none ./gradlew --no-daemon --offline -q bootJar && ...
```

## 이유
- **빠뜨릴 것이 없다**: 앞뒤가 같은 작업이라 뒤에서 쓸 파일은 앞에서 이미 받았다. 라이브러리의 종류가 늘어도 Dockerfile 은 고치지 않아도 된다.
- **설명이 틀리면 빌드가 실패한다**: 이번 일은 설명이 사실과 달랐는데도 이미지가 잘 만들어져서 몰랐다. 뒤 단계에서
  [인터넷을 끊어 두면](https://docs.docker.com/reference/dockerfile/#run---networknone), 앞에서 빠진 것이 생기는 순간 이미지가 만들어지지 않는다.
- **처음부터 만들 때도 손해가 없다**: 빈 프로그램을 한 번 더 만들지만, 이미지에 쓰지 않는 테스트용 라이브러리의 목록은 읽지 않게 됐다. 저장소에 요청하는
  횟수가 줄고, 걸리는 시간도 늘지 않았다(한 번씩 잰 값, [측정](../metrics.md)).

## 주의
- 빌드 설정(`build.gradle.kts`, `gradle/`)을 고치면 전처럼 그 모듈의 것을 모두 다시 받는다.
- 소스를 복사한 뒤의 단계에는 인터넷이 필요한 일을 넣지 못한다. 받을 것이 생기면 앞 단계에 둔다.
