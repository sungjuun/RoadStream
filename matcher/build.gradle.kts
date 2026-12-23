plugins {
	java
	id("org.springframework.boot") version "4.2.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "io.roadstream"
version = "0.0.1-SNAPSHOT"
description = "RoadStream HMM map matcher"

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(17)
	}
}

repositories {
	mavenCentral()
}

// 정확도 평가 도구. 정답 데이터가 있어야 돌릴 수 있는 개발용 코드라서 배포하는 jar 에 넣지 않으려고 소스를 나눈다.
val evalSources: SourceSet = sourceSets.create("eval") {
	compileClasspath += sourceSets.main.get().output
	runtimeClasspath += sourceSets.main.get().output
}
configurations["evalImplementation"].extendsFrom(configurations.implementation.get())
configurations["evalRuntimeOnly"].extendsFrom(configurations.runtimeOnly.get())

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-actuator")
	implementation("org.springframework.boot:spring-boot-starter-kafka")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.apache.kafka:kafka-streams")
	implementation("org.locationtech.jts:jts-core:1.20.0")
	runtimeOnly("io.micrometer:micrometer-registry-prometheus")
	runtimeOnly("org.postgresql:postgresql")
	annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
	testImplementation(evalSources.output)
	testImplementation("org.springframework.boot:spring-boot-starter-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.apache.kafka:kafka-streams-test-utils")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-kafka")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
	useJUnitPlatform()
	// 컨테이너를 띄우는 통합 테스트가 오래 걸려, 나머지 테스트와 동시에 돌린다
	maxParallelForks = 2
}

tasks.withType<JavaCompile> {
	options.encoding = "UTF-8"
}

// 정답과 대조해 정확도 표를 출력한다: ./gradlew evaluate  (다른 데이터로 재려면 -Pdata=<폴더>)
tasks.register<JavaExec>("evaluate") {
	group = "verification"
	description = "시뮬레이터의 정답 데이터로 맵매칭 정확도를 잰다"
	classpath = evalSources.runtimeClasspath
	mainClass = "io.roadstream.matcher.eval.EvaluateMain"
	args("../simulator/data/network/links.geojson", (findProperty("data") ?: "../simulator/data/output").toString())
	jvmArgs("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}

// 매칭 결과를 gps.matched.v1 과 같은 형식의 파일로 남긴다: ./gradlew exportMatched  (다른 데이터는 -Pdata=<폴더>)
// 5분 집계(aggregator/)의 정확도를 Kafka 없이 잴 때 입력으로 쓴다
tasks.register<JavaExec>("exportMatched") {
	group = "verification"
	description = "시뮬레이터 GPS 를 매칭한 결과를 <데이터 폴더>/matched.jsonl 로 쓴다"
	classpath = evalSources.runtimeClasspath
	mainClass = "io.roadstream.matcher.eval.ExportMain"
	args("../simulator/data/network/links.geojson", (findProperty("data") ?: "../simulator/data/output").toString())
	jvmArgs("-Dstdout.encoding=UTF-8", "-Dfile.encoding=UTF-8")
}
