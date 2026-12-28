# syntax=docker/dockerfile:1

# 이미 받아 둔 라이브러리를 끼워 넣을 자리. 평소에는 비어 있어 아래에서 새로 받는다. 자동 검사만 채운다(infra/ci/compose.yml)
FROM scratch AS saved-libs

# ---- 빌드 단계: JDK 로 실행 가능한 jar 를 만든다 ----
FROM eclipse-temurin:17-jdk-noble AS build
WORKDIR /src
COPY --from=saved-libs / /root/.gradle/caches/modules-2/
# 소스를 넣기 전에 빈 프로그램으로 똑같이 한 번 만들어, 만드는 데 드는 라이브러리를 모두 받아 둔다.
# 소스만 바뀌면 이 층은 캐시를 재사용한다. gradlew dependencies 로는 안 된다. 라이브러리의 목록만 받고 파일은 받지 않는다.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN mkdir -p src/main/java && echo 'class Empty { public static void main(String[] args) {} }' > src/main/java/Empty.java \
    && chmod +x gradlew && ./gradlew --no-daemon -q bootJar && rm -rf src build
COPY src src
# 인터넷을 끊고 만든다. 위에서 받아 두지 않은 것이 있으면 조용히 다시 받지 않고 여기서 실패한다.
RUN --network=none ./gradlew --no-daemon --offline -q bootJar && cp build/libs/aggregator-*.jar app.jar

# ---- 실행 단계: JRE 만 담은 작은 이미지 ----
FROM eclipse-temurin:17-jre-noble
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/* \
    && useradd --system --uid 1001 app
USER app
WORKDIR /app
COPY --from=build /src/app.jar app.jar
EXPOSE 8083
# 컨테이너 메모리 한도의 75% 를 힙으로 쓴다
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
