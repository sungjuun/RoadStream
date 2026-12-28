# syntax=docker/dockerfile:1

# 이미 받아 둔 라이브러리를 끼워 넣을 자리. 평소에는 비어 있어 아래에서 새로 받는다. 자동 검사만 채운다(infra/ci/compose.yml)
FROM scratch AS saved-libs

# ---- 빌드 단계: JDK 로 실행 가능한 jar 를 만든다 ----
FROM eclipse-temurin:17-jdk-noble AS build
WORKDIR /src
COPY --from=saved-libs / /root/.gradle/caches/modules-2/
# 빌드 설정만 먼저 복사해 의존성을 받는다. 소스만 바뀌면 이 층은 캐시를 재사용한다.
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
RUN chmod +x gradlew && ./gradlew --no-daemon -q dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon -q bootJar -x test && cp build/libs/aggregator-*.jar app.jar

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
